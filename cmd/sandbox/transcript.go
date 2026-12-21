package main

import (
	"bufio"
	"encoding/json"
	"errors"
	"io"
	"os"
	"path/filepath"
	"slices"
	"strings"
	"sync"
)

// Keep the public projection only. Tool results can contain full resume images.
type part struct {
	TS     string          `json:"ts"`
	Input  json.RawMessage `json:"input,omitempty"`
	Output []string        `json:"output,omitempty"`
	Images int             `json:"images,omitempty"`
	Actor  string          `json:"actor"`
	Text   string          `json:"text,omitempty"`
	Tool   string          `json:"tool,omitempty"`
	Call   string          `json:"call,omitempty"`
	Status string          `json:"status,omitempty"`
}

type transcript struct {
	mu      sync.Mutex
	offsets map[string]int64
	parts   []part
}

func (t *transcript) snapshot() []part {
	t.mu.Lock()
	defer t.mu.Unlock()
	out := make([]part, 0, len(t.parts))
	for _, p := range t.parts {
		if p.Call == "" || p.Tool != "" {
			if p.Tool == "view_resume" && p.Status == "done" {
				p.Output = nil
			}
			out = append(out, p)
		}
	}
	slices.SortStableFunc(out, func(a, b part) int { return strings.Compare(a.TS, b.TS) })
	return out
}

func (t *transcript) update(file string) error {
	f, err := os.Open(file)
	if err != nil {
		return err
	}
	defer f.Close()
	t.mu.Lock()
	defer t.mu.Unlock()
	if _, err = f.Seek(t.offsets[file], io.SeekStart); err != nil {
		return err
	}
	reader := bufio.NewReader(f)
	actor := filepath.Base(filepath.Dir(filepath.Dir(filepath.Dir(file))))
	for {
		line, err := reader.ReadBytes('\n')
		if errors.Is(err, io.EOF) {
			return nil
		}
		if err != nil {
			return err
		}
		if err = t.appendLine(actor, line); err != nil {
			return err
		}
		t.offsets[file] += int64(len(line))
	}
}

func (t *transcript) appendLine(actor string, line []byte) error {
	var record struct {
		Timestamp   string
		Type        string
		IsSidechain bool
		Message     struct{ Content json.RawMessage }
	}
	if err := json.Unmarshal(line, &record); err != nil {
		return err
	}
	data := record.Message.Content
	if record.IsSidechain || len(data) == 0 || data[0] != '[' {
		return nil
	}
	var blocks []struct {
		Type, Name, ID, Text string
		Input, Content       json.RawMessage
		Call                 string `json:"tool_use_id"`
		Failed               bool   `json:"is_error"`
	}
	if err := json.Unmarshal(data, &blocks); err != nil {
		return err
	}
	for _, b := range blocks {
		switch {
		case record.Type == "assistant" && b.Type == "text":
			t.parts = append(t.parts, part{Actor: actor, Text: b.Text, TS: record.Timestamp})
		case record.Type == "assistant" && b.Type == "tool_use" && b.ID != "":
			p := t.toolPart(actor, b.ID)
			p.TS = record.Timestamp
			p.Tool = strings.TrimPrefix(strings.TrimPrefix(b.Name, "mcp__resume__"), "mcp__cccc__")
			p.Input = toolInput(b.Input)
		case record.Type == "user" && b.Type == "tool_result" && b.Call != "":
			p := t.toolPart(actor, b.Call)
			p.Output, p.Images = toolResult(b.Content)
			p.Status = "done"
			if b.Failed {
				p.Status = "failed"
			}
		}
	}
	if len(t.parts) > 200 {
		t.parts = t.parts[len(t.parts)-200:]
	}
	return nil
}

// Claude can persist a tool result before its call in the same JSONL file.
func (t *transcript) toolPart(actor, call string) *part {
	for i := len(t.parts) - 1; i >= 0; i-- {
		p := &t.parts[i]
		if p.Actor == actor && p.Call == call {
			return p
		}
	}
	t.parts = append(t.parts, part{Actor: actor, Call: call, Status: "running"})
	return &t.parts[len(t.parts)-1]
}

func toolResult(raw json.RawMessage) ([]string, int) {
	var blocks []struct{ Type, Text string }
	if len(raw) == 0 {
		return nil, 0
	}
	if raw[0] == '"' {
		var text string
		if json.Unmarshal(raw, &text) != nil {
			return nil, 0
		}
		blocks = append(blocks, struct{ Type, Text string }{"text", text})
	} else if json.Unmarshal(raw, &blocks) != nil {
		return nil, 0
	}
	var texts []string
	images := 0
	remaining := 8192
	for _, b := range blocks {
		switch b.Type {
		case "image":
			images++
		case "text":
			if strings.HasPrefix(b.Text, "[Image:") || remaining == 0 {
				continue
			}
			if len(b.Text) > remaining {
				texts = append(texts, strings.ToValidUTF8(b.Text[:remaining], "")+"…")
				remaining = 0
			} else {
				texts = append(texts, b.Text)
				remaining -= len(b.Text)
			}
		}
	}
	return texts, images
}

func toolInput(raw json.RawMessage) json.RawMessage {
	var args map[string]json.RawMessage
	if len(raw) == 0 || json.Unmarshal(raw, &args) != nil {
		return nil
	}
	for k := range args {
		switch k {
		case "file_path", "old_string", "new_string", "content", "page_no", "block_ids", "problem", "job_title", "requirements", "html", "css", "title", "assignee", "notes", "action", "text", "to", "insight", "mode", "detail", "checklist", "question", "status", "limit":
		default:
			delete(args, k)
		}
	}
	if len(args) == 0 {
		return nil
	}
	data, _ := json.Marshal(args)
	if len(data) > 8192 {
		return json.RawMessage(`{"summary":"输入较长，仅展示调用结果"}`)
	}
	return data
}
