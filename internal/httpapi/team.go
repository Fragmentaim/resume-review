package httpapi

import (
	"net/http"
	"strconv"
	"time"

	"github.com/Fragmentaim/resume-review/internal/postgres"
	"github.com/Fragmentaim/resume-review/internal/resume"
	"gorm.io/gorm"
)

func (s *Server) withTeam(next func(http.ResponseWriter, *http.Request, *resume.Team)) http.HandlerFunc {
	return s.withVersion(func(w http.ResponseWriter, r *http.Request, v postgres.ResumeVersion) {
		t := s.resumes.Team
		if !t.Bound(v.ID) {
			serverError(w, gorm.ErrRecordNotFound)
			return
		}
		next(w, r, t)
	})
}

func (s *Server) teamEvents(w http.ResponseWriter, r *http.Request, t *resume.Team) {
	ctx := r.Context()
	controller := http.NewResponseController(w)
	sseHeaders(w)
	for {
		updates := t.Changes()
		data, err := t.Snapshot(ctx)
		if err != nil {
			if ctx.Err() == nil {
				serverError(w, err)
			}
			return
		}
		if writeSnapshot(w, controller, "", data) != nil || !waitForUpdate(w, r, controller, updates, nil, nil) {
			return
		}
	}
}

func (s *Server) teamPreview(w http.ResponseWriter, r *http.Request, t *resume.Team) {
	page, err := strconv.Atoi(r.URL.Query().Get("page"))
	if err != nil {
		replyError(w, 400, "page", "请输入页码")
		return
	}
	file, err := t.Preview(r.URL.Query().Get("revision"), page)
	if err != nil {
		serverError(w, err)
		return
	}
	defer file.Close()
	http.ServeContent(w, r, "preview.png", time.Time{}, file)
}

func (s *Server) teamAction(w http.ResponseWriter, r *http.Request, t *resume.Team) {
	ctx := r.Context()
	var err error
	var input struct {
		resume.Message
		Revision, ID string
		Ignored      bool
	}
	if !readJSON(w, r, &input) {
		return
	}
	switch r.PathValue("action") {
	case "send":
		err = t.Send(ctx, input.Message)
	case "stop":
		err = t.Stop(ctx)
	case "ignore":
		id, ok := idParam(w, input.ID)
		if !ok {
			return
		}
		err = t.Ignore(ctx, id, input.Ignored)
	case "accept", "reject":
		err = t.Decide(input.Revision, r.PathValue("action") == "accept")
	case "commit":
		version, saveErr := t.Commit(ctx, input.Revision)
		if saveErr == nil {
			if err := s.workflows.QueuePages(ctx, version.ID, len(version.Pages)); err != nil {
				replyError(w, 503, "ocr_queue", "版本已保存，解析投递失败，请刷新后重试解析。")
				return
			}
			jsonReply(w, 201, version)
			return
		}
		err = saveErr
	default:
		err = gorm.ErrRecordNotFound
	}
	if resume.IsInvalid(err) {
		replyError(w, 409, "team", err.Error())
		return
	}
	if err != nil {
		serverError(w, err)
		return
	}
	w.WriteHeader(204)
}
