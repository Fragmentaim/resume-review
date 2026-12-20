package main

import (
	"bufio"
	"encoding/json"
	"errors"
	"io"
	"os"
	"path/filepath"
	"strings"
	"sync"
)

// Keep the public projection only. Tool results can contain full resume images.
type part struct {
	Actor  string `json:"actor"`
	Text   string `json:"text,omitempty"`
	Tool   string `json:"tool,omitempty"`
	Call   string `json:"call,omitempty"`
	Status string `json:"status,omitempty"`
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
			out = append(out, p)
		}
	}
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
		Call                 string `json:"tool_use_id"`
		Failed               bool   `json:"is_error"`
	}
	if err := json.Unmarshal(data, &blocks); err != nil {
		return err
	}
	for _, b := range blocks {
		switch {
		case record.Type == "assistant" && b.Type == "text":
			t.parts = append(t.parts, part{Actor: actor, Text: b.Text})
		case record.Type == "assistant" && b.Type == "tool_use" && b.ID != "":
			p := t.toolPart(actor, b.ID)
			p.Tool = strings.TrimPrefix(strings.TrimPrefix(b.Name, "mcp__resume__"), "mcp__cccc__")
		case record.Type == "user" && b.Type == "tool_result" && b.Call != "":
			p := t.toolPart(actor, b.Call)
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
