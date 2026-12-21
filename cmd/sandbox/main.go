// The workspace runs without a network interface. Only the fixed endpoints
// on the private workspace socket are reachable from Claude.
package main

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log"
	"net"
	"net/http"
	"net/http/httputil"
	"os"
	"os/exec"
	"os/signal"
	"path/filepath"
	"syscall"
	"time"
)

const local = "http://127.0.0.1:9741"

var roles = [...]struct{ id, title string }{
	{"advisor", "简历顾问"}, {"editor", "简历编辑师"}, {"designer", "视觉设计师"}, {"reviewer", "质量审查员"},
}

func main() {
	if len(os.Args) == 3 && os.Args[1] == "hook" {
		if err := claudeHook(os.Args[2]); err != nil {
			fmt.Fprintln(os.Stderr, err)
			os.Exit(2)
		}
		return
	}
	if err := run(); err != nil {
		log.Fatal(err)
	}
}

func run() error {
	ctx, cancel := signal.NotifyContext(context.Background(), syscall.SIGTERM, os.Interrupt)
	defer cancel()
	listener, err := net.Listen("tcp", "127.0.0.1:9741")
	if err != nil {
		return err
	}
	proxy := &httputil.ReverseProxy{Rewrite: func(p *httputil.ProxyRequest) {
		p.Out.URL.Scheme = "http"
		p.Out.URL.Host = "workspace"
	}, Transport: &http.Transport{DialContext: func(ctx context.Context, _, _ string) (net.Conn, error) {
		return (&net.Dialer{}).DialContext(ctx, "unix", "/bridge/team.sock")
	}}}
	mux := http.NewServeMux()
	mux.Handle("/", proxy)
	watchSessions(mux, proxy)
	srv := http.Server{Handler: mux, ReadHeaderTimeout: 10 * time.Second}
	go func() {
		if err := srv.Serve(listener); !errors.Is(err, http.ErrServerClosed) {
			log.Print(err)
			cancel()
		}
	}()
	defer srv.Close()
	if err := daemon("start"); err != nil {
		return err
	}
	defer func() {
		if err := daemon("stop"); err != nil {
			log.Print(err)
		}
	}()
	id, err := provision()
	if err != nil {
		return err
	}
	log.Printf("ready %s", id)
	return control(ctx, id)
}

func daemon(action string) error {
	cmd := exec.Command("cccc", "daemon", action)
	cmd.Stdout = os.Stderr
	cmd.Stderr = os.Stderr
	return cmd.Run()
}

func call(req any) (json.RawMessage, error) {
	b, err := os.ReadFile(filepath.Join(os.Getenv("CCCC_HOME"), "daemon/ccccd.addr.json"))
	if err != nil {
		return nil, err
	}
	var addr struct{ Path string }
	if err = json.Unmarshal(b, &addr); err != nil {
		return nil, err
	}
	conn, err := net.DialTimeout("unix", addr.Path, 5*time.Second)
	if err != nil {
		return nil, err
	}
	defer conn.Close()
	if err = conn.SetDeadline(time.Now().Add(time.Minute)); err != nil {
		return nil, err
	}
	if err = json.NewEncoder(conn).Encode(req); err != nil {
		return nil, err
	}
	var reply struct {
		OK            bool
		Result, Error json.RawMessage
	}
	if err = json.NewDecoder(io.LimitReader(conn, 16<<20)).Decode(&reply); err != nil {
		return nil, err
	}
	if !reply.OK {
		return nil, fmt.Errorf("CCCC: %s", reply.Error)
	}
	return reply.Result, nil
}

type fields = map[string]any

func request(op string, args fields, out any) error {
	result, err := call(fields{"v": 1, "op": op, "args": args})
	if err != nil {
		return fmt.Errorf("%s: %w", op, err)
	}
	if out == nil {
		return nil
	}
	return json.Unmarshal(result, out)
}

func provision() (string, error) {
	var groups struct {
		Groups []struct {
			ID string `json:"group_id"`
		}
	}
	if err := request("group_list", fields{}, &groups); err != nil {
		return "", err
	}
	var group struct {
		ID string `json:"group_id"`
	}
	switch len(groups.Groups) {
	case 0:
		if err := request("group_create", fields{"title": "简评"}, &group); err != nil {
			return "", err
		}
	case 1:
		group.ID = groups.Groups[0].ID
	default:
		return "", errors.New("unexpected extra group")
	}
	if err := request("attach", fields{"group_id": group.ID, "path": "/work", "by": "user"}, nil); err != nil {
		return "", err
	}
	var list struct{ Actors []struct{ ID string } }
	if err := request("actor_list", fields{"group_id": group.ID}, &list); err != nil {
		return "", err
	}
	for i, role := range roles {
		op := "actor_add"
		if i < len(list.Actors) {
			if list.Actors[i].ID != role.id {
				return "", errors.New("unexpected actor")
			}
			op = "actor_update"
		}
		if err := os.MkdirAll("/work/"+role.id, 0700); err != nil {
			return "", err
		}
		home := "/state/" + role.id
		if err := os.MkdirAll(home, 0700); err != nil {
			return "", err
		}
		config := home + "/.claude.json"
		if _, err := os.Stat(config); os.IsNotExist(err) {
			if err = os.WriteFile(config, []byte(`{"hasCompletedOnboarding":true,"projects":{"/work":{"hasTrustDialogAccepted":true}}}`), 0600); err != nil {
				return "", err
			}
		} else if err != nil {
			return "", err
		}
		mcp := `{"mcpServers":{"resume":{"type":"http","url":"` + local + `/mcp/` + role.id + `"}}}`
		cmd := []string{"claude", "--mcp-config", mcp, "--append-system-prompt-file", "/roles/" + role.id + ".md"}
		fileArgs, err := fileTools(role.id)
		if err != nil {
			return "", err
		}
		cmd = append(cmd, fileArgs...)
		env := fields{
			"ANTHROPIC_MODEL":                          "deepseek-flash[1m]",
			"ANTHROPIC_DEFAULT_OPUS_MODEL":             "deepseek-flash[1m]",
			"ANTHROPIC_DEFAULT_SONNET_MODEL":           "deepseek-flash[1m]",
			"ANTHROPIC_DEFAULT_HAIKU_MODEL":            "deepseek-flash",
			"CLAUDE_CODE_SUBAGENT_MODEL":               "deepseek-flash",
			"CLAUDE_CODE_EFFORT_LEVEL":                 "max",
			"CLAUDE_CODE_AUTO_COMPACT_WINDOW":          "786432",
			"CLAUDE_CONFIG_DIR":                        home,
			"ANTHROPIC_AUTH_TOKEN":                     "workspace",
			"ANTHROPIC_BASE_URL":                       local + "/model/" + role.id,
			"CLAUDE_CODE_DISABLE_NONESSENTIAL_TRAFFIC": "1",
			"DISABLE_AUTOUPDATER":                      "1",
			"ENABLE_TOOL_SEARCH":                       "false",
		}
		if err := request(op, fields{"group_id": group.ID, "actor_id": role.id, "title": role.title, "runtime": "claude", "command": cmd, "env": env, "by": "user"}, nil); err != nil {
			return "", err
		}
	}
	return group.ID, nil
}
