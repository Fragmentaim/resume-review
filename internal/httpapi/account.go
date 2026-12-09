package httpapi

import (
	"errors"
	"net/http"
	"strings"

	"github.com/Fragmentaim/resume-review/internal/account"
	"github.com/Fragmentaim/resume-review/internal/agent"
	"github.com/Fragmentaim/resume-review/internal/postgres"
)

type credentials struct {
	Email    string `json:"email"`
	Password string `json:"password"`
}

func (s *Server) authConfig(w http.ResponseWriter, _ *http.Request) {
	mode := "password"
	if s.accounts.EmailLoginEnabled() {
		mode = "email"
	}
	jsonReply(w, http.StatusOK, map[string]string{"mode": mode})
}

func (s *Server) sendEmailCode(w http.ResponseWriter, r *http.Request) {
	var req struct {
		Email string `json:"email"`
	}
	if !readJSON(w, r, &req) {
		return
	}
	err := s.accounts.SendEmailCode(r.Context(), req.Email)
	switch {
	case errors.Is(err, account.ErrInvalidEmail):
		replyError(w, http.StatusBadRequest, "invalid_email", err.Error())
	case errors.Is(err, account.ErrCodeRateLimited):
		w.Header().Set("Retry-After", "60")
		replyError(w, http.StatusTooManyRequests, "code_rate_limited", err.Error())
	case err != nil:
		serverError(w, err)
	default:
		w.WriteHeader(http.StatusNoContent)
	}
}

func (s *Server) loginWithEmailCode(w http.ResponseWriter, r *http.Request) {
	var req struct {
		Email string `json:"email"`
		Code  string `json:"code"`
	}
	if !readJSON(w, r, &req) {
		return
	}
	user, err := s.accounts.LoginWithEmailCode(r.Context(), req.Email, req.Code)
	if errors.Is(err, account.ErrInvalidCode) {
		replyError(w, http.StatusUnauthorized, "invalid_code", err.Error())
		return
	}
	if err != nil {
		serverError(w, err)
		return
	}
	s.setSession(w, s.accounts.Token(user), int(account.SessionAge.Seconds()))
	jsonReply(w, http.StatusOK, user)
}

func (s *Server) register(w http.ResponseWriter, r *http.Request) {
	var req credentials
	if !readJSON(w, r, &req) {
		return
	}
	user, err := s.accounts.Register(r.Context(), req.Email, req.Password)
	switch {
	case errors.Is(err, account.ErrInvalidRegistration):
		replyError(w, 400, "invalid_registration", err.Error())
	case errors.Is(err, account.ErrDuplicateEmail):
		replyError(w, 409, "duplicate_email", err.Error())
	case err != nil:
		serverError(w, err)
	default:
		s.setSession(w, s.accounts.Token(user), int(account.SessionAge.Seconds()))
		jsonReply(w, 201, user)
	}
}

func (s *Server) login(w http.ResponseWriter, r *http.Request) {
	var req credentials
	if !readJSON(w, r, &req) {
		return
	}
	user, err := s.accounts.Login(r.Context(), req.Email, req.Password)
	if errors.Is(err, account.ErrCredentials) {
		replyError(w, 401, "invalid_credentials", err.Error())
		return
	}
	if err != nil {
		serverError(w, err)
		return
	}
	s.setSession(w, s.accounts.Token(user), int(account.SessionAge.Seconds()))
	jsonReply(w, 200, user)
}

func (s *Server) logout(w http.ResponseWriter, _ *http.Request) {
	s.setSession(w, "", -1)
	w.WriteHeader(204)
}

func (s *Server) me(w http.ResponseWriter, _ *http.Request, user postgres.User) {
	jsonReply(w, 200, user)
}

func (s *Server) setSession(w http.ResponseWriter, value string, age int) {
	http.SetCookie(w, &http.Cookie{Name: "resume_session", Value: value, Path: "/", HttpOnly: true, Secure: s.secure, SameSite: http.SameSiteStrictMode, MaxAge: age})
}

func (s *Server) users(w http.ResponseWriter, r *http.Request, _ postgres.User) {
	query := r.URL.Query()
	offset, limit := pagination(r)
	rows, total, err := s.accounts.List(r.Context(), strings.TrimSpace(query.Get("q")), query.Get("status"), offset, limit)
	if err != nil {
		serverError(w, err)
		return
	}
	jsonReply(w, 200, map[string]any{"items": rows, "total": total})
}

func (s *Server) userStatus(w http.ResponseWriter, r *http.Request, user postgres.User) {
	id, ok := idParam(w, r.PathValue("id"))
	if !ok {
		return
	}
	var req struct {
		Enabled *bool `json:"enabled"`
	}
	if !readJSON(w, r, &req) {
		return
	}
	if req.Enabled == nil {
		replyError(w, 400, "required", "请选择账号状态")
		return
	}
	err := s.accounts.SetEnabled(r.Context(), user.ID, id, *req.Enabled)
	if errors.Is(err, account.ErrLastAdmin) {
		replyError(w, 409, "admin_status", err.Error())
		return
	}
	if err != nil {
		serverError(w, err)
		return
	}
	w.WriteHeader(204)
}

func (s *Server) modelCalls(w http.ResponseWriter, r *http.Request, _ postgres.User) {
	q := r.URL.Query()
	runID := q.Get("runId")
	if runID != "" {
		var ok bool
		runID, ok = idParam(w, runID)
		if !ok {
			return
		}
	}
	offset, limit := pagination(r)
	rows, total, err := agent.ListCalls(r.Context(), s.db, q.Get("agent"), q.Get("status"), strings.TrimSpace(q.Get("q")), runID, offset, limit)
	if err != nil {
		serverError(w, err)
		return
	}
	jsonReply(w, 200, map[string]any{"items": rows, "total": total})
}
