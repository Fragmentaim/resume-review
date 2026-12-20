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
	"strings"
	"time"

	"github.com/fsnotify/fsnotify"
)

type message struct {
	ID   string `json:"id"`
	By   string `json:"by"`
	Data struct {
		Text string   `json:"text"`
		To   []string `json:"to"`
		Mode string   `json:"message_mode"`
	} `json:"data"`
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
	if err = watch.Add(os.Getenv("CCCC_HOME") + "/groups/" + id); err != nil {
		return err
	}
	mux := http.NewServeMux()
	mux.HandleFunc("GET /messages", func(w http.ResponseWriter, r *http.Request) {
		var page struct {
			Events []message `json:"events"`
		}
		if err := request("ledger_search", fields{"group_id": id, "kind": "chat", "limit": 200}, &page); err != nil {
			http.Error(w, err.Error(), 502)
			return
		}
		w.Header().Set("Content-Type", "application/json")
		if err := json.NewEncoder(w).Encode(page.Events); err != nil {
			log.Print(err)
		}
	})
	mux.HandleFunc("POST /send", func(w http.ResponseWriter, r *http.Request) {
		var m struct{ Role, ID, Text, Reply string }
		if err := json.NewDecoder(r.Body).Decode(&m); err != nil {
			http.Error(w, "invalid message", 400)
			return
		}
		args := fields{"group_id": id, "by": "user", "client_id": m.ID}
		op := "send"
		if m.Reply != "" {
			op = "reply_request_answer"
			args["source_event_id"] = m.Reply
			args["answer"] = fields{"v": 1, "text": m.Text}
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
	for {
		select {
		case <-ctx.Done():
			return nil
		case err := <-done:
			return err
		case err := <-watch.Errors:
			return fmt.Errorf("ledger: %w", err)
		case event := <-watch.Events:
			if !strings.HasSuffix(event.Name, "/ledger.jsonl") {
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
