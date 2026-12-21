package httpapi

import (
	"encoding/json"
	"errors"
	"io"
	"log/slog"
	"net/http"
	"os"
	"path"
	"path/filepath"
	"strconv"
	"strings"

	"github.com/Fragmentaim/resume-review/internal/account"
	"github.com/Fragmentaim/resume-review/internal/pagequeue"
	"github.com/Fragmentaim/resume-review/internal/postgres"
	"github.com/Fragmentaim/resume-review/internal/render"
	"github.com/Fragmentaim/resume-review/internal/resume"
	"github.com/Fragmentaim/resume-review/internal/telemetry"
	"github.com/google/uuid"
	"gorm.io/gorm"
)

type Server struct {
	accounts   *account.Service
	resumes    *resume.Service
	pagesQueue *pagequeue.Service
	renderer   *render.Service
	archive    *telemetry.Archive
	secure     bool
	uploads    chan struct{}
}

func New(accounts *account.Service, resumes *resume.Service, pagesQueue *pagequeue.Service, renderer *render.Service, archive *telemetry.Archive, secure bool, webDir string) http.Handler {
	server := &Server{accounts: accounts, resumes: resumes, pagesQueue: pagesQueue, renderer: renderer, archive: archive, secure: secure, uploads: make(chan struct{}, 3)}
	mux := http.NewServeMux()
	mux.HandleFunc("POST /api/auth/code", server.sendEmailCode)
	mux.HandleFunc("POST /api/auth/login", server.login)
	mux.HandleFunc("POST /api/auth/logout", server.logout)
	mux.HandleFunc("GET /api/auth/me", server.auth(false, server.me))
	mux.HandleFunc("POST /api/documents", server.auth(false, server.upload))
	mux.HandleFunc("GET /api/documents", server.auth(false, server.documents))
	mux.HandleFunc("GET /api/documents/{id}", server.auth(false, server.document))
	mux.HandleFunc("PATCH /api/documents/{id}", server.auth(false, server.manageDocument))
	mux.HandleFunc("DELETE /api/documents/{id}", server.auth(false, server.manageDocument))
	mux.HandleFunc("DELETE /api/versions/{id}", server.auth(false, server.deleteVersion))
	mux.HandleFunc("POST /api/documents/{id}/versions", server.auth(false, server.upload))
	mux.HandleFunc("GET /api/versions/{id}/team/events", server.withTeam(server.teamEvents))
	mux.HandleFunc("GET /api/versions/{id}/team/preview", server.withTeam(server.teamPreview))
	mux.HandleFunc("POST /api/versions/{id}/team/{action}", server.withTeam(server.teamAction))
	mux.HandleFunc("GET /api/versions/{id}/ocr", server.withVersion(server.pageStates))
	mux.HandleFunc("POST /api/versions/{id}/ocr", server.withVersion(server.retryOCR))
	mux.HandleFunc("PUT /api/versions/{id}/selection", server.withVersion(server.selectVersion))
	mux.HandleFunc("PATCH /api/versions/{id}", server.withVersion(server.renameVersion))
	mux.HandleFunc("GET /api/versions/{id}/file", server.withVersion(server.file))
	mux.HandleFunc("GET /api/admin/observations", server.auth(true, server.observations))
	mux.HandleFunc("GET /api/admin/observations/{runId}/{callId}", server.auth(true, server.observations))
	mux.HandleFunc("GET /api/admin/users", server.auth(true, server.users))
	mux.HandleFunc("PATCH /api/admin/users/{id}/status", server.auth(true, server.userStatus))
	mux.HandleFunc("GET /api/{rest...}", func(w http.ResponseWriter, r *http.Request) {
		replyError(w, http.StatusNotFound, "not_found", "接口不存在")
	})
	mux.HandleFunc("GET /", spa(webDir))
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("X-Content-Type-Options", "nosniff")
		w.Header().Set("Referrer-Policy", "same-origin")
		w.Header().Set("X-Frame-Options", "DENY")
		if strings.HasPrefix(r.URL.Path, "/api/") {
			w.Header().Set("Cache-Control", "no-store")
		}
		site := r.Header.Get("Sec-Fetch-Site")
		if r.Method != "GET" && r.Method != "HEAD" && (site == "cross-site" || site == "same-site") {
			replyError(w, http.StatusForbidden, "origin", "无法从当前页面提交此请求")
			return
		}
		mux.ServeHTTP(w, r)
	})
}

type userHandler func(http.ResponseWriter, *http.Request, postgres.User)

func (s *Server) auth(admin bool, next userHandler) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		cookie, err := r.Cookie("resume_session")
		if err != nil {
			replyError(w, 401, "unauthorized", "请先登录")
			return
		}
		user, err := s.accounts.User(r.Context(), cookie.Value)
		if errors.Is(err, account.ErrCredentials) {
			replyError(w, 401, "unauthorized", "登录已失效")
			return
		}
		if err != nil {
			serverError(w, err)
			return
		}
		if admin && user.Role != "admin" {
			replyError(w, 403, "forbidden", "需要管理员权限")
			return
		}
		next(w, r, user)
	}
}

func spa(dir string) http.HandlerFunc {
	files := http.FileServer(http.Dir(dir))
	return func(w http.ResponseWriter, r *http.Request) {
		name := path.Clean("/" + r.URL.Path)
		if strings.HasPrefix(name, "/assets/") || name == "/favicon.svg" {
			files.ServeHTTP(w, r)
			return
		}
		file := filepath.Join(dir, "index.html")
		if _, err := os.Stat(file); err != nil {
			http.Error(w, "Frontend is not built. See README.md.", 503)
			return
		}
		w.Header().Set("Cache-Control", "no-cache")
		http.ServeFile(w, r, file)
	}
}

func readJSON(w http.ResponseWriter, r *http.Request, dst any) bool {
	r.Body = http.MaxBytesReader(w, r.Body, 64<<10)
	decoder := json.NewDecoder(r.Body)
	if err := decoder.Decode(dst); err != nil {
		replyError(w, 400, "invalid_request", "请求内容格式错误")
		return false
	}
	if err := decoder.Decode(new(any)); err != io.EOF {
		replyError(w, 400, "invalid_request", "请求只能包含一个 JSON 对象")
		return false
	}
	return true
}

func jsonReply(w http.ResponseWriter, status int, data any) {
	w.Header().Set("Content-Type", "application/json; charset=utf-8")
	w.WriteHeader(status)
	_ = json.NewEncoder(w).Encode(data)
}

func replyError(w http.ResponseWriter, status int, code, message string) {
	jsonReply(w, status, map[string]any{"error": map[string]string{"code": code, "message": message}})
}

func serverError(w http.ResponseWriter, err error) {
	if resume.IsInvalid(err) {
		replyError(w, 409, "conflict", err.Error())
		return
	}
	if errors.Is(err, gorm.ErrRecordNotFound) {
		replyError(w, 404, "not_found", "找不到该记录")
		return
	}
	slog.Error("请求失败", "error", err)
	replyError(w, 500, "internal", "服务暂时无法完成请求")
}

func idParam(w http.ResponseWriter, value string) (string, bool) {
	id, err := uuid.Parse(value)
	if err != nil {
		replyError(w, 400, "invalid_id", "记录 ID 无效")
		return "", false
	}
	return id.String(), true
}

func pagination(r *http.Request) (int, int) {
	p, _ := strconv.Atoi(r.URL.Query().Get("page"))
	size, _ := strconv.Atoi(r.URL.Query().Get("pageSize"))
	if size < 1 || size > 100 {
		size = 20
	}
	if p < 1 || p > 100000 {
		p = 1
	}
	return (p - 1) * size, size
}
