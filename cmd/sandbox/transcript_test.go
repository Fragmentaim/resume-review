package main

import (
	"encoding/json"
	"os"
	"path/filepath"
	"strings"
	"testing"
)

func TestTranscript(t *testing.T) {
	dir := filepath.Join(t.TempDir(), "editor", "projects", "-work")
	if err := os.MkdirAll(dir, 0700); err != nil {
		t.Fatal(err)
	}
	path := filepath.Join(dir, "test.jsonl")
	f, err := os.Create(path)
	if err != nil {
		t.Fatal(err)
	}
	defer f.Close()
	history := transcript{offsets: map[string]int64{}}
	for _, line := range []string{
		`{"type":"assistant","message":{"content":[{"type":"thinking","thinking":"secret"},{"type":"text","text":"核对原文"},{"type":"tool_use","id":"c1","name":"mcp__resume__view_resume","input":{"data":"secret"}}]}}` + "\n",
		`{"type":"user","message":{"content":[{"type":"tool_result","tool_use_id":"c1",`,
		`"content":"secret"}]}}` + "\n",
	} {
		if _, err = f.WriteString(line); err != nil {
			t.Fatal(err)
		}
		if err = history.update(path); err != nil {
			t.Fatal(err)
		}
	}
	parts := history.snapshot()
	data, err := json.Marshal(parts)
	if err != nil || strings.Contains(string(data), "secret") || len(parts) != 2 || parts[0].Actor != "editor" || parts[1].Status != "done" || parts[1].Tool != "view_resume" {
		t.Fatal(string(data), err)
	}
}
