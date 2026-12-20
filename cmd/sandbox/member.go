package main

import (
	"bufio"
	"encoding/json"
	"fmt"
	"os"
	"os/exec"
	"path/filepath"
	"strings"
	"syscall"

	"golang.org/x/term"
)

// CCCC sends a startup preamble and then one CR-terminated envelope per delivery.
func member() error {
	if _, err := term.MakeRaw(int(os.Stdin.Fd())); err != nil {
		return err
	}
	role := os.Getenv("CCCC_ACTOR_ID")
	reader := bufio.NewReader(os.Stdin)
	for {
		line, err := reader.ReadString('\r')
		if err != nil {
			return err
		}
		if !strings.Contains(line, "[event_id=") {
			continue
		}
		if err := turn(role, line); err != nil {
			return err
		}
	}
}

func turn(role, prompt string) error {
	// Serialize expensive CLI processes within this version, including peer handoffs.
	lock, err := os.OpenFile("/state/turn.lock", os.O_CREATE|os.O_RDWR, 0600)
	if err != nil {
		return err
	}
	defer lock.Close()
	if err = syscall.Flock(int(lock.Fd()), syscall.LOCK_EX); err != nil {
		return err
	}
	home := "/state/" + role
	mcp, err := json.Marshal(fields{"mcpServers": fields{
		"cccc": fields{"command": "cccc", "args": []string{"mcp"}, "env": fields{
			"CCCC_HOME": os.Getenv("CCCC_HOME"), "CCCC_GROUP_ID": os.Getenv("CCCC_GROUP_ID"), "CCCC_ACTOR_ID": role,
		}},
		"resume": fields{"type": "http", "url": local + "/mcp/" + role},
	}})
	if err != nil {
		return err
	}
	args := []string{"-p", "--model", os.Getenv("MODEL_NAME"),
		"--permission-mode", "dontAsk", "--disable-slash-commands", "--strict-mcp-config",
		"--tools", "", "--allowedTools", "mcp__cccc", "mcp__resume",
		"--mcp-config", string(mcp), "--append-system-prompt-file", "/roles/" + role + ".md"}
	history, err := filepath.Glob(home + "/projects/-work/*.jsonl")
	if err != nil {
		return err
	}
	if len(history) > 0 {
		args = append(args, "--continue")
	}
	cmd := exec.Command("claude", args...)
	cmd.Stdin = strings.NewReader(prompt)
	cmd.Stdout, cmd.Stderr = os.Stdout, os.Stderr
	cmd.Env = append(os.Environ(), "CLAUDE_CONFIG_DIR="+home, "ANTHROPIC_AUTH_TOKEN=workspace",
		"ANTHROPIC_BASE_URL="+local+"/model/"+role, "CLAUDE_CODE_DISABLE_NONESSENTIAL_TRAFFIC=1",
		"DISABLE_AUTOUPDATER=1", "ENABLE_TOOL_SEARCH=false")
	if err := cmd.Run(); err != nil {
		return fmt.Errorf("member %s: %w", role, err)
	}
	return nil
}
