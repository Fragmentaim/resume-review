package agent

import (
	"context"
	"encoding/json"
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
	"github.com/google/uuid"
)

// Exercise Eino's actual OpenAI adapter, including tool schemas, follow-up
// messages and the event log. Only the HTTP peer and page recognizer are fake.
func TestEinoReview(t *testing.T) {
	db := testdb.Open(t)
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
	if err := os.WriteFile(store.Path("page.png"), []byte("png"), 0600); err != nil {
		t.Fatal(err)
	}
	docs := resume.New(db)
	doc, err := docs.CreateUpload(ctx, owner.ID, "示例简历", render.Asset{Pages: []render.Page{{No: 1, Key: "page.png"}}})
	if err != nil {
		t.Fatal(err)
	}
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		var req struct {
			Messages []json.RawMessage `json:"messages"`
			Tools    []struct {
				Function struct {
					Name        string
					Description string
					Parameters  json.RawMessage
				}
			}
		}
		if err := json.NewDecoder(r.Body).Decode(&req); err != nil || len(req.Messages) < 2 || len(req.Tools) != 1 {
			t.Error("malformed model request", err)
			w.WriteHeader(400)
			return
		}
		fn := req.Tools[0].Function
		if fn.Description == "" || !strings.Contains(string(fn.Parameters), "blockIds") || !strings.Contains(string(req.Messages[1]), "P1-B02") || !strings.Contains(string(req.Messages[1]), "data:image/png;base64,") {
			t.Error("missing tool schema, paragraph index or image", fn.Name)
		}
		msg := map[string]any{"role": "assistant", "content": "<think>private-details</think>核对完成", "reasoning_content": "private-details"}
		reason := "stop"
		if len(req.Messages) == 2 {
			args := `{"priority":"normal","problem":"改进表达","deductPoints":1,"blockIds":["P1-B01"]}`
			if fn.Name == "add_job_match_result" {
				args = `{"kind":"required","requirement":"Go","reason":"使用 Go","status":"met","blockIds":["P1-B02"]}`
			}
			reason = "tool_calls"
			msg["tool_calls"] = []any{map[string]any{"id": "call-" + fn.Name, "type": "function", "function": map[string]string{"name": fn.Name, "arguments": args}}}
		} else if !strings.Contains(string(req.Messages[len(req.Messages)-1]), "accepted") {
			t.Error("tool result missing from next turn")
		}
		w.Header().Set("Content-Type", "application/json")
		if err := json.NewEncoder(w).Encode(map[string]any{"choices": []any{map[string]any{"index": 0, "finish_reason": reason, "message": msg}}}); err != nil {
			t.Error(err)
		}
	}))
	defer server.Close()
	engine, err := New(ctx, db, store, Config{Mode: "live", BaseURL: server.URL + "/v1", APIKey: "test", DefaultModel: "test-model"})
	if err != nil {
		t.Fatal(err)
	}
	service := workflow.New(db, docs, store, engine, ocr.Fixture{})
	run := postgres.WorkflowRun{ID: uuid.NewString(), Kind: "review", ReviewContext: "JD 要求 Go", VersionID: doc.LatestVersionID}
	if err := service.Submit(ctx, run, doc.ID); err != nil {
		t.Fatal(err)
	}
	changed, unsubscribe := service.Subscribe(run.ID)
	defer unsubscribe()
	if err := service.Start(ctx, 2); err != nil {
		t.Fatal(err)
	}
	defer func() { cancel(); service.Wait() }()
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
		if body.Name == "resume.activity" {
			counts[body.Value.Kind]++
		}
	}
	if counts["message"] != 6 || counts["tool_started"] != 3 || counts["tool_finished"] != 3 {
		t.Fatalf("missing activity: %v", counts)
	}
}
