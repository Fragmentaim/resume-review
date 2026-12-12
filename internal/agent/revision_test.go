package agent

import (
	"context"
	"encoding/json"
	"strings"
	"testing"

	"github.com/Fragmentaim/resume-review/internal/workflow"
	"github.com/cloudwego/eino/schema"
)

func TestRevisionFileTools(t *testing.T) {
	work := &workspace{folder: t.TempDir()}
	engine := &Engine{}
	tools := map[string]agentTool{}
	for _, tool := range engine.revisionTools(work, nil) {
		tools[tool.info.Name] = tool
	}
	var events []workflow.Activity
	input := workflow.Input{Report: func(_ context.Context, event workflow.Activity) error {
		events = append(events, event)
		return nil
	}}
	invoke := func(name, raw string, reject bool) string {
		t.Helper()
		call := schema.ToolCall{ID: "test", Function: schema.FunctionCall{Name: name, Arguments: raw}}
		message, _, rejected, err := executeTool(t.Context(), input, workflow.Revision, tools[name], call)
		if err != nil || rejected != reject {
			t.Fatalf("%s: rejected=%v err=%v", name, rejected, err)
		}
		return message.Content
	}
	invoke("write_file", `{"name":"resume.html","content":"<p>private source</p>"}`, false)
	invoke("edit_file", `{"name":"resume.html","oldText":"source","newText":"draft"}`, false)
	data := invoke("read_file", `{"name":"resume.html"}`, false)
	if !strings.Contains(data, "private draft") {
		t.Fatal("model did not receive the edited file")
	}
	invoke("read_file", `{"name":"private-path"}`, true)
	invoke("write_file", `{"name":"resume.css","content":"`+strings.Repeat("x", (192<<10)+1)+`"}`, true)
	invoke("render_resume", `{}`, true) // No CSS file was written.
	log, err := json.Marshal(events)
	if err != nil || strings.Contains(string(log), "private") || len(log) > 4096 {
		t.Fatal("file contents or rejected arguments were copied to activity events")
	}
}
