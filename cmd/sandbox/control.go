package main

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"log"
	"net"
	"net/http"
	"os"
	"path/filepath"
	"strings"
	"time"

	"github.com/fsnotify/fsnotify"
)

type message struct {
	ID   string `json:"id"`
	By   string `json:"by"`
	TS   string `json:"ts"`
	Data struct {
		Text     string   `json:"text"`
		To       []string `json:"to"`
		Mode     string   `json:"message_mode"`
		Reply    string   `json:"reply_to,omitempty"`
		Question *struct {
			Context string `json:"context,omitempty"`
			Prompt  string `json:"prompt"`
			Options []struct {
				ID          string `json:"id"`
				Label       string `json:"label"`
				Consequence string `json:"consequence,omitempty"`
			} `json:"options,omitempty"`
		} `json:"question,omitempty"`
		Answer *struct {
			Option string `json:"option_id,omitempty"`
			Text   string `json:"text,omitempty"`
		} `json:"answer,omitempty"`
	} `json:"data"`
}

func messages(id string) ([]message, error) {
	var page struct {
		Events []message `json:"events"`
	}
	err := request("ledger_search", fields{"group_id": id, "kind": "chat", "limit": 200}, &page)
	for i := range page.Events {
		d := &page.Events[i].Data
		if d.Question != nil {
			d.Text = d.Question.Prompt
		}
	}
	return page.Events, err
}

type member struct {
	ID      string `json:"id"`
	Running bool   `json:"running"`
	Enabled bool   `json:"enabled"`
	State   string `json:"effective_working_state"`
}

func members(id string) ([]member, error) {
	var result struct {
		Actors []member `json:"actors"`
	}
	err := request("actor_list", fields{"group_id": id}, &result)
	return result.Actors, err
}

type task struct {
	ID           string   `json:"id"`
	Title        string   `json:"title"`
	Status       string   `json:"status"`
	Assignee     string   `json:"assignee"`
	WaitingOn    string   `json:"waiting_on,omitempty"`
	Dependencies []string `json:"open_blocked_by,omitempty"`
}

func saveHistory(id string, history *transcript) error {
	chat, err := messages(id)
	if err != nil {
		return err
	}
	actors, err := members(id)
	if err != nil {
		return err
	}
	var board struct {
		Tasks []task `json:"tasks"`
	}
	if err := request("task_list", fields{"group_id": id}, &board); err != nil {
		return err
	}
	working := []string{}
	for _, a := range actors {
		if a.Running && a.State == "working" {
			working = append(working, a.ID)
		}
	}
	data, err := json.Marshal(fields{"messages": chat, "activity": history.snapshot(), "working": working, "tasks": board.Tasks})
	if err != nil {
		return err
	}
	if err = os.WriteFile("/bridge/history.tmp", data, 0600); err != nil {
		return err
	}
	return os.Rename("/bridge/history.tmp", "/bridge/history.json")
}

func control(ctx context.Context, id string) error {
	const socket = "/bridge/control.sock"
	if err := os.Remove(socket); err != nil && !errors.Is(err, os.ErrNotExist) {
		return err
	}
	listener, err := net.Listen("unix", socket)
	if err != nil {
		return err
	}
	defer listener.Close()
	watch, err := fsnotify.NewWatcher()
	if err != nil {
		return err
	}
	defer watch.Close()
	groupDir := filepath.Join(os.Getenv("CCCC_HOME"), "groups", id)
	ledger, err := os.Stat(filepath.Join(groupDir, "ledger.jsonl"))
	if err != nil {
		return err
	}
	offset := ledger.Size()
	if err = watch.Add(groupDir); err != nil {
		return err
	}
	history := transcript{offsets: make(map[string]int64)}
	for _, role := range roles {
		dir := filepath.Join("/state", role.id, "projects", "-work")
		if err = os.MkdirAll(dir, 0700); err != nil {
			return err
		}
		if err = watch.Add(dir); err != nil {
			return err
		}
		entries, err := os.ReadDir(dir)
		if err != nil {
			return err
		}
		for _, e := range entries {
			if strings.HasSuffix(e.Name(), ".jsonl") {
				if err = history.update(filepath.Join(dir, e.Name())); err != nil {
					return err
				}
			}
		}
	}
	mux := http.NewServeMux()
	mux.HandleFunc("GET /activity", func(w http.ResponseWriter, r *http.Request) {
		if err := json.NewEncoder(w).Encode(history.snapshot()); err != nil {
			log.Print(err)
		}
	})
	mux.HandleFunc("GET /members", func(w http.ResponseWriter, r *http.Request) {
		actors, err := members(id)
		if err != nil {
			http.Error(w, err.Error(), 502)
			return
		}
		if err := json.NewEncoder(w).Encode(actors); err != nil {
			log.Print(err)
		}
	})
	mux.HandleFunc("GET /messages", func(w http.ResponseWriter, r *http.Request) {
		chat, err := messages(id)
		if err != nil {
			http.Error(w, err.Error(), 502)
			return
		}
		w.Header().Set("Content-Type", "application/json")
		if err := json.NewEncoder(w).Encode(chat); err != nil {
			log.Print(err)
		}
	})
	mux.HandleFunc("POST /send", func(w http.ResponseWriter, r *http.Request) {
		var m struct{ Role, ID, Text, Reply, Option string }
		if err := json.NewDecoder(r.Body).Decode(&m); err != nil {
			http.Error(w, "invalid message", 400)
			return
		}
		args := fields{"group_id": id, "by": "user", "client_id": m.ID}
		op := "send"
		if m.Reply != "" {
			op = "reply_request_answer"
			args["source_event_id"] = m.Reply
			if m.Option != "" {
				args["answer"] = fields{"v": 1, "option_id": m.Option}
			} else {
				args["answer"] = fields{"v": 1, "text": m.Text}
			}
		} else {
			args["text"] = m.Text
			args["to"] = []string{m.Role}
			args["message_mode"] = "send"
		}
		if err := request(op, args, nil); err != nil {
			http.Error(w, err.Error(), 502)
			return
		}
		w.WriteHeader(204)
	})
	mux.HandleFunc("POST /stop", func(w http.ResponseWriter, r *http.Request) {
		if err := request("group_stop", fields{"group_id": id, "by": "user"}, nil); err != nil {
			http.Error(w, err.Error(), 502)
			return
		}
		w.WriteHeader(204)
	})
	server := http.Server{Handler: mux, ReadHeaderTimeout: 5 * time.Second}
	done := make(chan error, 1)
	go func() { done <- server.Serve(listener) }()
	defer server.Close()
	client := http.Client{Timeout: 3 * time.Second}
	idle := time.NewTimer(15 * time.Minute)
	defer idle.Stop()
	if err = saveHistory(id, &history); err != nil {
		return err
	}
	for {
		select {
		case <-idle.C:
			return request("group_stop", fields{"group_id": id, "by": "user"}, nil)
		case <-ctx.Done():
			return nil
		case err := <-done:
			return err
		case err := <-watch.Errors:
			return fmt.Errorf("ledger: %w", err)
		case event := <-watch.Events:
			if !event.Has(fsnotify.Write) || !strings.HasSuffix(event.Name, ".jsonl") {
				continue
			}
			if filepath.Base(event.Name) == "ledger.jsonl" {
				offset, err = stops(event.Name, offset)
				if err != nil {
					log.Print(err)
				}
			} else {
				if err = history.update(event.Name); err != nil {
					log.Print(err)
					continue
				}
			}
			idle.Reset(15 * time.Minute)
			if err = saveHistory(id, &history); err != nil {
				log.Print(err)
				continue
			}
			resp, err := client.Post(local+"/changed", "application/json", nil)
			if err != nil {
				log.Print(err)
				continue
			}
			resp.Body.Close()
		}
	}
}
