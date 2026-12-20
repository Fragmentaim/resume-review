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

func TestResultBeforeCall(t *testing.T) {
	var h transcript
	add := func(actor, line string) {
		t.Helper()
		if err := h.appendLine(actor, []byte(line)); err != nil {
			t.Fatal(err)
		}
	}
	const call = `{"type":"assistant","message":{"content":[{"type":"tool_use","id":"c1","name":"mcp__resume__view_resume"}]}}`
	const success = `{"type":"user","message":{"content":[{"type":"tool_result","tool_use_id":"c1"}]}}`
	add("advisor", success)
	add("editor", `{"type":"user","message":{"content":[{"type":"tool_result","tool_use_id":"c1","is_error":true}]}}`)
	if len(h.snapshot()) != 0 {
		t.Fatal("showed a result before its tool was known")
	}
	add("advisor", call)
	add("editor", call)
	parts := h.snapshot()
	if len(parts) != 2 || parts[0].Actor != "advisor" || parts[0].Status != "done" || parts[1].Status != "failed" {
		t.Fatal(parts)
	}
}

func TestToolDetails(t *testing.T) {
	var h transcript
	for _, line := range []string{
		`{"timestamp":"2026-12-20T16:15:06.500Z","type":"user","message":{"content":[{"type":"tool_result","tool_use_id":"c","content":[{"type":"text","text":"首段"},{"type":"image","source":{"data":"secret"}}]}]}}`,
		`{"timestamp":"2026-12-20T16:15:06.300Z","type":"assistant","message":{"content":[{"type":"tool_use","id":"c","name":"mcp__resume__get_ocr_blocks","input":{"page_no":2,"token":"secret"}}]}}`,
		`{"timestamp":"2026-12-20T16:15:05.200Z","type":"assistant","message":{"content":[{"type":"text","text":"检查第二页"}]}}`,
	} {
		if err := h.appendLine("editor", []byte(line)); err != nil {
			t.Fatal(err)
		}
	}
	v := h.snapshot()
	b, _ := json.Marshal(v)
	if len(v) != 2 || v[0].Text != "检查第二页" || v[1].Images != 1 || string(v[1].Input) != `{"page_no":2}` || v[1].Output[0] != "首段" || strings.Contains(string(b), "secret") {
		t.Fatal(string(b))
	}
}
