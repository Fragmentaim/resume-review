package main

import (
	"encoding/json"
	"os"
	"path/filepath"
	"strings"
	"testing"
)

func TestHookMetadata(t *testing.T) {
	var hook fileEvent
	if err := json.Unmarshal([]byte(`{"hook_event_name":"PostToolUse","tool_use_id":"call-1","tool_name":"Write","tool_input":{"content":"private","file_path":"/work/draft/resume.html"},"tool_response":{"data":"private"}}`), &hook); err != nil {
		t.Fatal(err)
	}
	data, err := json.Marshal(hook.Event)
	if err != nil || hook.Event.Call != "call-1" || hook.Input.File == "" || strings.Contains(string(data), "private") || strings.Contains(string(data), "resume.html") {
		t.Fatal(string(data), err)
	}
}

func TestLedgerKeepsPartialLine(t *testing.T) {
	path := filepath.Join(t.TempDir(), "ledger.jsonl")
	past := `{"kind":"actor.stop"}` + "\n"
	line := `{"kind":"chat.message"}` + "\n"
	if err := os.WriteFile(path, []byte(past+line+`{"kind":`), 0600); err != nil {
		t.Fatal(err)
	}
	n, err := stops(path, int64(len(past)))
	if err != nil || n != int64(len(past+line)) {
		t.Fatal(n, err)
	}
}

func TestWorkspacePaths(t *testing.T) {
	for _, tc := range []struct {
		role, tool, path string
		allowed          bool
	}{
		{"advisor", "Read", "/work/draft/resume.html", true},
		{"editor", "Read", "/work/draft/resume.css", true},
		{"reviewer", "Read", "/work/original/page-1.png", true},
		{"designer", "Read", "/state/designer/projects/-work/test/tool-results/cache.png", true},
		{"designer", "Read", "/state/editor/projects/-work/test/tool-results/cache.png", false},
		{"designer", "Read", "/work/../bridge/history.json", false},
		{"designer", "Write", "/work/original/page-1.png", false},
		{"designer", "Write", "/work/tmp/test.txt", true},
		{"designer", "Edit", "/work/draft/resume.css", true},
		{"editor", "Edit", "/work/draft/resume.html", true},
		{"editor", "Edit", "/work/draft/resume.css", false},
	} {
		var event fileEvent
		event.Session = "test"
		event.Tool = tc.tool
		event.Input.File = tc.path
		if (checkPath(tc.role, event) == nil) != tc.allowed {
			t.Errorf("%+v", tc)
		}
	}
}
