package agent

import (
	"context"
	"encoding/json"
	"fmt"
	"net/http"
	"net/http/httptest"
	"os"
	"strings"
	"testing"
	"time"

	"github.com/Fragmentaim/resume-review/internal/ocr"
	"github.com/Fragmentaim/resume-review/internal/postgres"
	"github.com/Fragmentaim/resume-review/internal/render"
	"github.com/Fragmentaim/resume-review/internal/resume"
	"github.com/Fragmentaim/resume-review/internal/testdb"
	"github.com/Fragmentaim/resume-review/internal/workflow"
	"github.com/cloudwego/eino/schema"
	"github.com/google/uuid"
	"go.opentelemetry.io/otel"
	"go.opentelemetry.io/otel/propagation"
	sdk "go.opentelemetry.io/otel/sdk/trace"
	"go.opentelemetry.io/otel/sdk/trace/tracetest"
)

// Exercise Eino's actual OpenAI adapter, including tool schemas, follow-up
// messages and the event log. Only the HTTP peer and page recognizer are fake.
func TestEinoReview(t *testing.T) {
	url := os.Getenv("TEST_AMQP_URL")
	if url == "" {
		t.Skip("set TEST_AMQP_URL to an isolated RabbitMQ vhost")
	}
	db := testdb.Open(t)
	recorder := tracetest.NewSpanRecorder()
	provider := sdk.NewTracerProvider(sdk.WithSpanProcessor(recorder))
	otel.SetTracerProvider(provider)
	otel.SetTextMapPropagator(propagation.TraceContext{})
	defer provider.Shutdown(context.Background())
	store, err := render.New(t.TempDir(), "")
	if err != nil {
		t.Fatal(err)
	}
	ctx, cancel := context.WithTimeout(t.Context(), 15*time.Second)
	defer cancel()
	owner := postgres.User{ID: uuid.NewString(), Email: "owner@example.test", Role: "user", Enabled: true}
	if err := db.Create(&owner).Error; err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(store.Path("page-1.png"), []byte("png"), 0600); err != nil {
		t.Fatal(err)
	}
	docs := resume.New(db)
	doc, err := docs.CreateUpload(ctx, owner.ID, "示例简历", render.Asset{ID: ".", Pages: []render.Page{{No: 1}}})
	if err != nil {
		t.Fatal(err)
	}
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		var req struct {
			Stream   bool
			Messages []json.RawMessage `json:"messages"`
			Tools    []struct {
				Function struct {
					Name        string
					Description string
					Parameters  json.RawMessage
				}
			}
		}
		if err := json.NewDecoder(r.Body).Decode(&req); err != nil || !req.Stream || len(req.Messages) < 2 || len(req.Tools) != 1 {
			t.Error("malformed model request", err)
			w.WriteHeader(400)
			return
		}
		fn := req.Tools[0].Function
		if fn.Description == "" || !strings.Contains(string(fn.Parameters), "blockIds") || !strings.Contains(string(req.Messages[1]), "P1-B02") || !strings.Contains(string(req.Messages[1]), "data:image/png;base64,") {
			t.Error("missing tool schema, paragraph index or image", fn.Name)
		}
		msg := map[string]any{"role": "assistant", "content": "完成", "reasoning_content": "private-details"}
		reason := "stop"
		if len(req.Messages) == 2 {
			args := `{"priority":"normal","problem":"改进表达","deductPoints":1,"blockIds":["P1-B01"]}`
			if fn.Name == "add_job_match_result" {
				args = `{"kind":"required","requirement":"Go","reason":"使用 Go","status":"met","blockIds":["P1-B02"]}`
			}
			reason = "tool_calls"
			msg["tool_calls"] = []any{map[string]any{"index": 0, "id": "call-" + fn.Name, "type": "function", "function": map[string]string{"name": fn.Name, "arguments": args}}}
		} else if !strings.Contains(string(req.Messages[len(req.Messages)-1]), "accepted") {
			t.Error("tool result missing from next turn")
		}
		w.Header().Set("Content-Type", "text/event-stream")
		for _, part := range []map[string]any{{"content": "<thi"}, {"content": "nk>private-details</think>核对"}, msg} {
			data, err := json.Marshal(map[string]any{"choices": []any{map[string]any{"index": 0, "delta": part}}})
			if err != nil {
				t.Error(err)
				return
			}
			fmt.Fprintf(w, "data: %s\n\n", data)
		}
		fmt.Fprintf(w, "data: {\"choices\":[{\"index\":0,\"delta\":{},\"finish_reason\":%q}]}\n\ndata: [DONE]\n\n", reason)
	}))
	defer server.Close()
	engine, err := New(ctx, store, Config{Mode: "live", BaseURL: server.URL + "/v1", APIKey: "test", DefaultModel: "test-model"})
	if err != nil {
		t.Fatal(err)
	}
	service := workflow.New(db, docs, store, engine, ocr.Fixture{}, nil)
	run := postgres.WorkflowRun{ID: uuid.NewString(), Kind: "review", ReviewContext: "JD 要求 Go", VersionID: doc.LatestVersionID}
	if err := service.Start(ctx, 2, url, cancel); err != nil {
		t.Fatal(err)
	}
	defer func() { cancel(); service.Wait(); checkTrace(t, recorder.Ended()) }()
	changed, unsubscribe := service.Subscribe(run.ID)
	defer unsubscribe()
	if err := service.Submit(ctx, run, doc.ID); err != nil {
		t.Fatal(err)
	}
	if err := service.QueuePages(ctx, run.VersionID, []render.Page{{No: 1}}); err != nil {
		t.Fatal(err)
	}
	for {
		select {
		case <-ctx.Done():
			t.Fatal(ctx.Err())
		case <-changed:
			snapshot, err := service.Snapshot(ctx, run.ID)
			if err != nil {
				t.Fatal(err)
			}
			if snapshot.FinishedAt == nil {
				continue
			}
			if snapshot.Status != "succeeded" || len(snapshot.Findings) != 3 {
				t.Fatalf("unexpected review: %+v", snapshot)
			}
		}
		break
	}
	events, err := service.Events(ctx, run.ID, 0)
	if err != nil {
		t.Fatal(err)
	}
	counts := map[string]int{}
	for _, event := range events {
		var body struct {
			Name  string
			Value workflow.Activity
		}
		if err := json.Unmarshal(event.Payload, &body); err != nil {
			t.Fatal(err)
		}
		if strings.Contains(string(event.Payload), "private-details") || strings.Contains(string(event.Payload), "data:image/") {
			t.Fatal("private model data in SSE")
		}
		if body.Name == "resume.activity" && body.Value.Kind == "message" && body.Value.Text != "核对完成" {
			t.Fatalf("incomplete public message: %q", body.Value.Text)
		}
		if body.Name == "resume.activity" {
			counts[body.Value.Kind]++
		}
	}
	if counts["message"] != 6 || counts["tool_started"] != 3 || counts["tool_finished"] != 3 {
		t.Fatalf("missing activity: %v", counts)
	}
}

func TestPublicStream(t *testing.T) {
	var shown []string
	reader := schema.StreamReaderFromArray([]*schema.Message{
		{Content: "核对项目经历<thi"},
		{Content: "nk>private-details</think>完毕", ReasoningContent: "private-details"},
	})
	msg, err := readReply(reader, func(text string) { shown = append(shown, text) }, nil)
	if err != nil || visibleText(msg.Content) != "核对项目经历完毕" || len(shown) < 2 || shown[0] != "核对项目经历" || shown[len(shown)-1] != "" || strings.Contains(strings.Join(shown, ""), "private") {
		t.Fatalf("unexpected preview: %q, %v", shown, err)
	}
}

func checkTrace(t *testing.T, spans []sdk.ReadOnlySpan) {
	t.Helper()
	counts := map[string]int{}
	parents := map[string]string{}
	for _, s := range spans {
		parents[s.SpanContext().SpanID().String()] = s.Name()
		counts[s.Name()]++
		attrs := fmt.Sprint(s.Attributes())
		for _, private := range []string{"private-details", "data:image/", "改进表达", "JD 要求"} {
			if strings.Contains(attrs, private) {
				t.Fatalf("sensitive attribute on %s", s.Name())
			}
		}
	}
	for _, s := range spans {
		parent := parents[s.Parent().SpanID().String()]
		switch {
		case s.Name() == "workflow.review" && parent != "resume.runs publish",
			s.Name() == "ocr.page" && parent != "resume.pages publish",
			strings.HasPrefix(s.Name(), "agent.") && parent != "workflow.review",
			(s.Name() == "llm.chat" || strings.HasPrefix(s.Name(), "tool.")) && !strings.HasPrefix(parent, "agent."):
			t.Errorf("%s unexpected parent %s", s.Name(), parent)
		}
	}
	if counts["llm.chat"] != 6 || counts["workflow.review"] != 1 || counts["ocr.page"] != 1 || counts["agent.job"] != 1 {
		t.Errorf("unexpected spans %v", counts)
	}
}
