package main

import (
	"bufio"
	"bytes"
	"encoding/json"
	"errors"
	"io"
	"log"
	"net/http"
	"os"
	"strconv"
	"strings"
	"time"

	"github.com/Fragmentaim/resume-review/internal/runtimeevent"
)

var eventClient = http.Client{Timeout: time.Second}

func report(role string, event runtimeevent.Event) {
	dst := local + "/runtime/" + role
	if event.Kind == "SessionStart" || event.Kind == "SessionEnd" {
		dst = local + "/session/" + role
	}
	data, err := json.Marshal(event)
	if err != nil {
		log.Print(err)
		return
	}
	resp, err := eventClient.Post(dst, "application/json", bytes.NewReader(data))
	if err != nil {
		log.Printf("runtime event %s: %v", data, err)
		return
	}
	resp.Body.Close()
	if resp.StatusCode != 204 {
		log.Printf("runtime event %s: %s", data, resp.Status)
	}
}

// An abrupt exit cannot run Claude's SessionEnd hook. Read CCCC's own stop
// records, starting at the end of the previous container's persistent ledger.
func stops(path string, offset int64) (int64, error) {
	f, err := os.Open(path)
	if err != nil {
		return offset, err
	}
	defer f.Close()
	if _, err = f.Seek(offset, io.SeekStart); err != nil {
		return offset, err
	}
	r := bufio.NewReader(f)
	for {
		line, err := r.ReadBytes('\n')
		if errors.Is(err, io.EOF) {
			return offset, nil
		}
		if err != nil {
			return offset, err
		}
		offset += int64(len(line))
		var row struct {
			Kind string
			Data struct {
				Actor    string `json:"actor_id"`
				Reason   string
				ExitCode *int `json:"exit_code"`
			}
		}
		if err = json.Unmarshal(line, &row); err != nil {
			return offset, err
		}
		if row.Kind != "actor.stop" {
			continue
		}
		event := runtimeevent.Event{Kind: "ActorStop", Reason: row.Data.Reason, ExitCode: row.Data.ExitCode}
		event.OOMKills = oomKills()
		report(row.Data.Actor, event)
	}
}

func oomKills() *int {
	data, err := os.ReadFile("/sys/fs/cgroup/memory.events")
	if err != nil {
		log.Print(err)
		return nil
	}
	for _, line := range strings.Split(string(data), "\n") {
		if v, ok := strings.CutPrefix(line, "oom_kill "); ok {
			n, err := strconv.Atoi(v)
			if err != nil {
				log.Print(err)
				return nil
			}
			return &n
		}
	}
	return nil
}
