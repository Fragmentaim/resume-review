package resume

import (
	"bytes"
	"context"
	"encoding/json"
	"io"
	"log/slog"
	"net/http"
	"slices"
	"strings"
	"time"

	"github.com/Fragmentaim/resume-review/internal/runtimeevent"
	"github.com/Fragmentaim/resume-review/internal/telemetry"
	"github.com/google/uuid"
	"go.opentelemetry.io/otel/attribute"
	"go.opentelemetry.io/otel/codes"
	"go.opentelemetry.io/otel/trace"
)

func (s *Team) traceCall(ctx context.Context, role, name string) (context.Context, trace.Span) {
	id := uuid.NewString()
	ctx, span := telemetry.Tracer.Start(ctx, name, trace.WithAttributes(attribute.String("run.id", id), attribute.String("version.id", s.version.ID), attribute.String("agent", role)))
	return s.config.archive.Bind(ctx, id), span
}

func (s *Team) toolCall(ctx context.Context, role, name string, args json.RawMessage) (content, error) {
	start := time.Now()
	ctx, span := s.traceCall(ctx, role, "tool."+name)
	result, err := s.invoke(ctx, role, name, args)
	if telemetry.Recording(ctx) {
		var texts []string
		for _, item := range result {
			if text, ok := item["text"].(string); ok {
				texts = append(texts, text)
			}
		}
		telemetry.Record(ctx, object{"input": args, "output": texts})
	}
	telemetry.Finish(ctx, span, start, "tool", err != nil, attribute.String("tool", name))
	return result, err
}

type modelStream struct {
	http.ResponseWriter
	ctx                   context.Context
	start                 time.Time
	status                int
	pending               bytes.Buffer
	text                  strings.Builder
	input, output, cached int
	first                 bool
}

func (w *modelStream) Unwrap() http.ResponseWriter { return w.ResponseWriter }

func (w *modelStream) WriteHeader(code int) { w.status = code; w.ResponseWriter.WriteHeader(code) }

func (w *modelStream) Write(p []byte) (int, error) {
	n, err := w.ResponseWriter.Write(p)
	for len(p) > 0 {
		line, rest, ok := bytes.Cut(p, []byte("\n"))
		w.pending.Write(line)
		if !ok {
			break
		}
		w.event(w.pending.Bytes())
		w.pending.Reset()
		p = rest
	}
	return n, err
}

func (w *modelStream) event(line []byte) {
	raw, ok := bytes.CutPrefix(line, []byte("data:"))
	if !ok {
		return
	}
	type usage struct {
		Input  int `json:"input_tokens"`
		Output int `json:"output_tokens"`
		Cached int `json:"cache_read_input_tokens"`
	}
	var chunk struct {
		Type    string
		Message struct{ Usage usage }
		Usage   usage
		Delta   struct{ Text string }
	}
	if json.Unmarshal(raw, &chunk) != nil {
		return
	}
	switch chunk.Type {
	case "message_start":
		w.input = chunk.Message.Usage.Input
		w.cached = chunk.Message.Usage.Cached
	case "message_delta":
		w.output = chunk.Usage.Output
	case "content_block_delta":
		if !w.first {
			telemetry.FirstToken(w.ctx, w.start)
			w.first = true
		}
		w.text.WriteString(chunk.Delta.Text)
	}
}

func (s *Team) observeModel(next http.Handler) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		role := r.PathValue("role")
		start := time.Now()
		ctx, span := s.traceCall(r.Context(), role, "llm.chat")
		stream := &modelStream{ResponseWriter: w, ctx: ctx, start: start}
		defer func() {
			telemetry.Finish(ctx, span, start, "llm.chat", stream.status != 200 || ctx.Err() != nil, attribute.String("agent", role))
		}()
		data, err := io.ReadAll(r.Body)
		if err != nil {
			http.Error(w, "model request interrupted", 400)
			return
		}
		r.Body = io.NopCloser(bytes.NewReader(data))
		var req struct {
			Model    string
			Messages []struct {
				Role    string
				Content json.RawMessage
			}
		}
		if json.Unmarshal(data, &req) != nil {
			http.Error(w, "invalid model request", 400)
			return
		}
		span.SetAttributes(attribute.String("model", req.Model))
		next.ServeHTTP(stream, r.WithContext(ctx))
		span.SetAttributes(attribute.Int("llm.tokens.cached", stream.cached))
		telemetry.Tokens(ctx, "input", stream.input, attribute.String("agent", role))
		telemetry.Tokens(ctx, "output", stream.output, attribute.String("agent", role))
		if telemetry.Recording(ctx) {
			var prompt []string
			for i := len(req.Messages) - 1; i >= 0; i-- {
				msg := req.Messages[i]
				if msg.Role != "user" {
					continue
				}
				var parts []struct{ Type, Text string }
				if json.Unmarshal(msg.Content, &parts) == nil {
					for _, p := range parts {
						if p.Type == "text" {
							prompt = append(prompt, p.Text)
						}
					}
				} else {
					var text string
					if json.Unmarshal(msg.Content, &text) == nil {
						prompt = append(prompt, text)
					}
				}
				break
			}
			telemetry.Record(ctx, object{"input": prompt, "output": stream.text.String(), "status": stream.status})
		}
	}
}

func (s *Team) runtimeEvent(w http.ResponseWriter, r *http.Request) {
	role := r.PathValue("role")
	var e runtimeevent.Event
	if !slices.Contains(all, role) || json.NewDecoder(r.Body).Decode(&e) != nil {
		w.WriteHeader(400)
		return
	}
	failed := false
	switch e.Kind {
	case "SessionStart", "SessionEnd":
	case "PreToolUse", "PostToolUse":
		failed = e.Reason != ""
	case "PostToolUseFailure":
		failed = true
	case "ProcessExit":
		failed = e.Reason == "missing_session_end"
	case "ActorStop":
		failed = e.ExitCode != nil && *e.ExitCode != 0 || e.ExitCode == nil && e.Reason == "process_exit"
	default:
		w.WriteHeader(400)
		return
	}
	slog.Info("agent.runtime", "version", s.version.ID, "role", role, "event", e, "failed", failed)
	ctx, span := s.traceCall(r.Context(), role, "runtime."+e.Kind)
	span.SetAttributes(attribute.Int("process.pid", e.PID), attribute.String("session.id", e.Session), attribute.String("tool.id", e.Call), attribute.String("tool", e.Tool), attribute.String("reason", e.Reason))
	if failed {
		span.SetStatus(codes.Error, e.Kind)
	}
	if telemetry.Recording(ctx) {
		telemetry.Record(ctx, object{"input": object{"version": s.version.ID, "role": role}, "output": e})
	}
	span.End()
	telemetry.RuntimeEvent(ctx, role, e.Kind, failed)
	w.WriteHeader(204)
}
