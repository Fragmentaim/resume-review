package main

import (
	"bytes"
	"encoding/json"
	"errors"
	"io"
	"log"
	"net/http"
	"sync"

	"github.com/Fragmentaim/resume-review/internal/runtimeevent"
	"golang.org/x/sys/unix"
)

// Claude's supervisor can restart a worker without stopping the CCCC actor.
// A pidfd follows the specific process even if the kernel later reuses its PID.
func watchSessions(mux *http.ServeMux, proxy http.Handler) {
	var active sync.Map
	mux.HandleFunc("POST /session/{role}", func(w http.ResponseWriter, r *http.Request) {
		var data bytes.Buffer
		var e runtimeevent.Event
		if err := json.NewDecoder(io.TeeReader(r.Body, &data)).Decode(&e); err != nil || e.PID <= 1 {
			w.WriteHeader(400)
			return
		}
		if e.Kind == "SessionEnd" {
			active.Delete(e.PID)
		} else if _, loaded := active.LoadOrStore(e.PID, true); !loaded {
			fd, err := unix.PidfdOpen(e.PID, 0)
			if err != nil {
				active.Delete(e.PID)
				log.Printf("watch Claude pid=%d: %v", e.PID, err)
			} else {
				go waitForExit(fd, r.PathValue("role"), e, &active)
			}
		}
		r.Body = io.NopCloser(&data)
		r.URL.Path = "/runtime/" + r.PathValue("role")
		proxy.ServeHTTP(w, r)
	})
}

func waitForExit(fd int, role string, e runtimeevent.Event, active *sync.Map) {
	defer unix.Close(fd)
	poll := []unix.PollFd{{Fd: int32(fd), Events: unix.POLLIN}}
	for {
		_, err := unix.Poll(poll, -1)
		if errors.Is(err, unix.EINTR) {
			continue
		}
		_, missing := active.LoadAndDelete(e.PID)
		if err != nil {
			log.Print(err)
			return
		}
		exit := runtimeevent.Event{Kind: "ProcessExit", PID: e.PID, Session: e.Session, OOMKills: oomKills()}
		if missing {
			exit.Reason = "missing_session_end"
		}
		report(role, exit)
		return
	}
}
