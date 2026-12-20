package httpapi

import (
	"encoding/json"
	"errors"
	"fmt"
	"net/http"
	"strconv"
	"time"
	"unicode/utf8"

	"github.com/Fragmentaim/resume-review/internal/postgres"
	"github.com/Fragmentaim/resume-review/internal/workflow"
)

type runInput struct {
	ThreadID       string `json:"threadId"`
	RunID          string `json:"runId"`
	ForwardedProps struct {
		VersionID         string `json:"versionId"`
		ReviewContext     string `json:"reviewContext"`
		SourceReviewRunID string `json:"sourceReviewRunId"`
	} `json:"forwardedProps"`
}

func (s *Server) start(kind string) userHandler {
	return func(w http.ResponseWriter, r *http.Request, user postgres.User) {
		var input runInput
		if !readJSON(w, r, &input) {
			return
		}
		documentID, ok := idParam(w, input.ThreadID)
		if !ok {
			return
		}
		id, ok := idParam(w, input.RunID)
		if !ok {
			return
		}
		request := postgres.WorkflowRun{ID: id, Kind: kind}
		if kind == "revise" {
			sourceID, ok := idParam(w, input.ForwardedProps.SourceReviewRunID)
			if !ok {
				return
			}
			source, err := s.workflows.Owned(r.Context(), user.ID, sourceID)
			if err != nil {
				serverError(w, err)
				return
			}
			if source.Kind != "review" || source.Status != "succeeded" {
				replyError(w, 409, "review_required", workflow.ErrSource.Error())
				return
			}
			request.SourceReviewRunID = &source.ID
			request.VersionID = source.VersionID
			request.ReviewContext = source.ReviewContext
		} else {
			versionID, ok := idParam(w, input.ForwardedProps.VersionID)
			if !ok {
				return
			}
			request.VersionID = versionID
			request.ReviewContext = input.ForwardedProps.ReviewContext
			if utf8.RuneCountInString(request.ReviewContext) > 12000 {
				replyError(w, 400, "context_length", "补充信息最多 12,000 个字符")
				return
			}
		}
		version, err := s.resumes.OwnedVersion(r.Context(), user.ID, request.VersionID)
		if err != nil {
			serverError(w, err)
			return
		}
		if version.DocumentID != documentID {
			replyError(w, 404, "not_found", "找不到该简历版本")
			return
		}
		if s.resumes.Team.Bound(version.ID) {
			replyError(w, 409, "team_version", "该版本已交给简评团队，请从对话发起任务")
			return
		}
		err = s.workflows.Submit(r.Context(), request, documentID)
		if errors.Is(err, workflow.ErrConflict) {
			replyError(w, 409, "run_conflict", err.Error())
			return
		}
		if err != nil {
			serverError(w, err)
			return
		}
		s.stream(w, r, id, 0)
	}
}

func (s *Server) run(w http.ResponseWriter, r *http.Request, user postgres.User) {
	id, ok := idParam(w, r.PathValue("runId"))
	if !ok {
		return
	}
	if _, err := s.workflows.Owned(r.Context(), user.ID, id); err != nil {
		serverError(w, err)
		return
	}
	view, err := s.workflows.Snapshot(r.Context(), id)
	if err != nil {
		serverError(w, err)
		return
	}
	jsonReply(w, 200, view)
}

func (s *Server) events(w http.ResponseWriter, r *http.Request, user postgres.User) {
	id, ok := idParam(w, r.PathValue("runId"))
	if !ok {
		return
	}
	run, err := s.workflows.Owned(r.Context(), user.ID, id)
	if err != nil {
		serverError(w, err)
		return
	}
	raw := r.URL.Query().Get("after")
	if raw == "" {
		raw = r.Header.Get("Last-Event-ID")
	}
	after := int64(0)
	if raw != "" {
		after, err = strconv.ParseInt(raw, 10, 64)
		if err != nil || after < 0 || after > run.LastEventSeq {
			replyError(w, 400, "invalid_cursor", "事件位置无效")
			return
		}
	}
	if run.FinishedAt != nil && after == run.LastEventSeq {
		sseHeaders(w)
		w.WriteHeader(200)
		return
	}
	s.stream(w, r, id, after)
}

func sseHeaders(w http.ResponseWriter) {
	w.Header().Set("Content-Type", "text/event-stream")
	w.Header().Set("Cache-Control", "no-cache, no-transform")
	w.Header().Set("X-Accel-Buffering", "no")
}

func (s *Server) stream(w http.ResponseWriter, r *http.Request, id string, after int64) {
	controller := http.NewResponseController(w)
	sseHeaders(w)
	w.WriteHeader(200)
	if err := controller.Flush(); err != nil {
		return
	}
	updates, cancel := s.workflows.Subscribe(id)
	defer cancel()
	drafts, closeDrafts := s.workflows.SubscribeText(id)
	defer closeDrafts()
	sendPreview := func() error { return writeSnapshot(w, controller, "event: preview\n", s.workflows.Preview(id)) }
	if sendPreview() != nil {
		return
	}
	ctx := r.Context()
	for {
		events, err := s.workflows.Events(ctx, id, after)
		if err != nil {
			return
		}
		for _, event := range events {
			if _, err := fmt.Fprintf(w, "id: %d\ndata: %s\n\n", event.Seq, event.Payload); err != nil {
				return
			}
			after = event.Seq
			if event.EventType == "RUN_FINISHED" || event.EventType == "RUN_ERROR" {
				_ = controller.Flush()
				return
			}
		}
		if len(events) > 0 {
			if err := controller.Flush(); err != nil {
				return
			}
		}
		if len(events) == 100 {
			continue
		}
		if !waitForUpdate(w, r, controller, updates, drafts, sendPreview) {
			return
		}
	}
}

// Snapshots have no event ID. Only persisted run events advance the cursor.
func writeSnapshot(w http.ResponseWriter, controller *http.ResponseController, prefix string, value any) error {
	data, err := json.Marshal(value)
	if err != nil {
		return err
	}
	if _, err := fmt.Fprintf(w, "%sdata: %s\n\n", prefix, data); err != nil {
		return err
	}
	return controller.Flush()
}

// A nil text channel disables previews on the page-state stream. Heartbeats
// keep the proxy connection alive without querying PostgreSQL.
func waitForUpdate(w http.ResponseWriter, r *http.Request, controller *http.ResponseController, updates, text <-chan struct{}, preview func() error) bool {
	heartbeat := time.NewTicker(15 * time.Second)
	defer heartbeat.Stop()
	for {
		select {
		case <-r.Context().Done():
			return false
		case <-updates:
			return true
		case <-text:
			if preview() != nil {
				return false
			}
		case <-heartbeat.C:
			if _, err := fmt.Fprint(w, ": keep-alive\n\n"); err != nil || controller.Flush() != nil {
				return false
			}
		}
	}
}
