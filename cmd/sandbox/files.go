package main

import (
	"encoding/json"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"strings"

	"github.com/Fragmentaim/resume-review/internal/runtimeevent"
)

func fileTools(role string) ([]string, error) {
	tools := "Read,Glob,Grep,Skill"
	if role == "designer" || role == "editor" {
		tools += ",Write,Edit"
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
		File    string `json:"file_path"`
		Path    string `json:"path"`
		Pattern string `json:"pattern"`
	} `json:"tool_input"`
}

func claudeHook(role string) error {
	var event fileEvent
	if err := json.NewDecoder(os.Stdin).Decode(&event); err != nil {
		return err
	}
	var err error
	if event.Kind == "PreToolUse" {
		switch event.Tool {
		case "Read", "Write", "Edit", "Glob", "Grep":
			err = checkPath(role, event)
			if err != nil {
				event.Reason = "file_access"
			} else {
				fmt.Println(`{"hookSpecificOutput":{"hookEventName":"PreToolUse","permissionDecision":"allow"}}`)
			}
		}
	}
	event.PID = os.Getppid()
	report(role, event.Event)
	return err
}

func checkPath(role string, event fileEvent) error {
	path := event.Input.File
	if event.Tool == "Glob" || event.Tool == "Grep" {
		path = event.Input.Path
		if event.Tool == "Glob" && !filepath.IsLocal(event.Input.Pattern) {
			return errors.New("请在 /work 内使用相对路径匹配文件")
		}
	}
	if !filepath.IsAbs(path) {
		path = filepath.Join("/work", path)
	}
	path = filepath.Clean(path)
	if event.Tool == "Read" || event.Tool == "Glob" || event.Tool == "Grep" {
		if path == "/work" || strings.HasPrefix(path, "/work/") {
			return nil
		}
		if event.Tool == "Read" && strings.HasPrefix(path, "/state/"+role+"/projects/-work/"+event.Session+"/tool-results/") {
			return nil
		}
		return errors.New("只能访问 /work 和本会话的工具结果")
	}
	if strings.HasPrefix(path, "/work/tmp/") || path == "/work/draft/resume.html" || (role == "designer" && path == "/work/draft/resume.css") {
		return nil
	}
	return errors.New("请在 /work/tmp 创建临时文件，候选稿位于 /work/draft，样式由设计师修改")
}
