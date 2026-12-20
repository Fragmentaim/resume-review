package agent

import (
	"encoding/json"
	"log/slog"
	"net/http"
	"strings"

	"github.com/cloudwego/eino/schema"
)

// Read Eino's serialized request including bound tool schemas and per-turn options.
// Never inspect HTTP headers, or modify the provider's copy.
type requestCapture struct{}
type captureKey struct{}
type capturedRequest map[string]any

func (requestCapture) RoundTrip(r *http.Request) (*http.Response, error) {
	if dest, ok := r.Context().Value(captureKey{}).(*capturedRequest); ok && r.GetBody != nil {
		body, err := r.GetBody()
		if err == nil {
			var data capturedRequest
			err = json.NewDecoder(body).Decode(&data)
			body.Close()
			if err == nil {
				stripPrivate(data)
				*dest = data
			}
		}
		if err != nil {
			slog.Warn("模型请求快照读取失败")
		}
	}
	return http.DefaultTransport.RoundTrip(r)
}

func stripPrivate(data capturedRequest) {
	messages, _ := data["messages"].([]any)
	imageNo := 0
	for _, raw := range messages {
		msg, _ := raw.(map[string]any)
		delete(msg, "reasoning_content")
		delete(msg, "reasoning")
		delete(msg, "reasoning_details")
		if msg["role"] == "assistant" {
			if text, ok := msg["content"].(string); ok {
				msg["content"] = thinking.ReplaceAllString(text, "")
			}
		}
		parts, _ := msg["content"].([]any)
		for _, v := range parts {
			part, _ := v.(map[string]any)
			if part["type"] == "image_url" {
				imageNo++
				delete(part, "image_url")
				part["image_index"] = imageNo
			}
		}
	}
}

func publicReply(m *schema.Message) any {
	if m == nil {
		return nil
	}
	out := map[string]any{"role": m.Role, "content": strings.TrimSpace(thinking.ReplaceAllString(m.Content, ""))}
	calls := make([]any, 0, len(m.ToolCalls))
	for _, call := range m.ToolCalls {
		calls = append(calls, map[string]any{"id": call.ID, "type": call.Type, "function": map[string]string{"name": call.Function.Name, "arguments": call.Function.Arguments}})
	}
	out["tool_calls"] = calls
	if m.ResponseMeta != nil {
		out["finish_reason"] = m.ResponseMeta.FinishReason
		out["usage"] = m.ResponseMeta.Usage
	}
	return out
}
