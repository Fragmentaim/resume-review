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
	if err := json.Unmarshal([]byte(`{"hook_event_name":"PostToolUse","tool_use_id":"call-1","tool_name":"Write","tool_input":{"content":"private","file_path":"/work/designer/resume.html"},"tool_response":{"data":"private"}}`), &hook); err != nil {
		t.Fatal(err)
	}
	data, err := json.Marshal(hook.Event)
	if err != nil || hook.Event.Call != "call-1" || hook.Input.Path == "" || strings.Contains(string(data), "private") || strings.Contains(string(data), "resume.html") {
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
