package main

import (
	"bytes"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"os"
	"path/filepath"
	"strings"

	"github.com/Fragmentaim/resume-review/internal/runtimeevent"
)

func fileTools(role string) ([]string, error) {
	tools := "Read"
	if role == "designer" || role == "editor" {
		tools = "Read,Write,Edit"
	}
	hooks := fields{}
	for _, name := range []string{"SessionStart", "SessionEnd", "PreToolUse", "PostToolUse", "PostToolUseFailure"} {
		hooks[name] = []fields{{"hooks": []fields{{"type": "command", "command": "exec /usr/local/bin/sandbox hook " + role}}}}
	}
	settings, err := json.Marshal(fields{"hooks": hooks})
	if err != nil {
		return nil, err
	}
	return []string{"--tools", tools, "--settings", string(settings)}, nil
}

type fileEvent struct {
	runtimeevent.Event
	Input struct {
		Path string `json:"file_path"`
	} `json:"tool_input"`
}

func claudeHook(role string) error {
	var event fileEvent
	if err := json.NewDecoder(os.Stdin).Decode(&event); err != nil {
		return err
	}
	var err error
	switch event.Tool {
	case "Read", "Write", "Edit":
		if event.Kind == "PreToolUse" || (event.Kind == "PostToolUse" && event.Tool != "Read") {
			err = fileHook(role, event)
			if err != nil {
				event.Reason = "draft_sync"
				if event.Kind == "PreToolUse" {
					event.Reason = "file_access"
				}
			}
		}
	}
	event.PID = os.Getppid()
	report(role, event.Event)
	return err
}

func fileHook(role string, event fileEvent) error {
	path, err := filepath.Abs(event.Input.Path)
	if err != nil {
		return err
	}
	dir := "/work/" + role
	if filepath.Dir(path) != dir || (filepath.Base(path) != "resume.html" && filepath.Base(path) != "resume.css") {
		return fmt.Errorf("只能访问 %s 下的 resume.html 和 resume.css", dir)
	}
	if event.Tool != "Read" && role != "designer" && !(role == "editor" && filepath.Ext(path) == ".html") {
		return errors.New("当前角色无权修改此文件")
	}
	if err := syncFile(local+"/draft/"+role, path, event); err != nil {
		return err
	}
	if event.Kind == "PreToolUse" {
		fmt.Println(`{"hookSpecificOutput":{"hookEventName":"PreToolUse","permissionDecision":"allow"}}`)
	}
	return nil
}

// Each file carries the revision seen by this role's last Read. Never refresh a
// stale writer's revision from another role's newer draft before a write.
func syncFile(endpoint, path string, event fileEvent) error {
	key := strings.TrimPrefix(filepath.Ext(path), ".")
	stamp := path + ".revision"
	if event.Tool == "Read" {
		resp, err := http.Get(endpoint)
		if err != nil {
			return err
		}
		defer resp.Body.Close()
		d, err := draftResponse(resp)
		if err != nil {
			return err
		}
		if err := os.WriteFile(path, []byte(d[key]), 0600); err != nil {
			return err
		}
		return os.WriteFile(stamp, []byte(d["revision"]), 0600)
	}
	rev, err := os.ReadFile(stamp)
	if errors.Is(err, os.ErrNotExist) {
		return errors.New("请先用 Read 读取目标文件")
	}
	if err != nil || event.Kind == "PreToolUse" {
		return err
	}
	content, err := os.ReadFile(path)
	if err != nil {
		return err
	}
	data, err := json.Marshal(map[string]string{"revision": string(rev), key: string(content)})
	if err != nil {
		return err
	}
	resp, err := http.Post(endpoint, "application/json", bytes.NewReader(data))
	if err != nil {
		return err
	}
	defer resp.Body.Close()
	d, err := draftResponse(resp)
	if err != nil {
		return err
	}
	return os.WriteFile(stamp, []byte(d["revision"]), 0600)
}

func draftResponse(resp *http.Response) (map[string]string, error) {
	if resp.StatusCode != http.StatusOK {
		body, err := io.ReadAll(resp.Body)
		if err != nil {
			return nil, err
		}
		return nil, fmt.Errorf("候选稿未同步，请重新 Read。%s", body)
	}
	var data map[string]string
	err := json.NewDecoder(resp.Body).Decode(&data)
	return data, err
}
