package httpapi

import (
	"errors"
	"io"
	"mime"
	"net/http"
	"path/filepath"
	"slices"
	"strconv"
	"strings"
	"time"
	"unicode/utf8"

	"github.com/Fragmentaim/resume-review/internal/postgres"
	"github.com/Fragmentaim/resume-review/internal/render"
	"github.com/Fragmentaim/resume-review/internal/telemetry"
	"go.opentelemetry.io/otel/attribute"
)

func (s *Server) documents(w http.ResponseWriter, r *http.Request, user postgres.User) {
	docs, err := s.resumes.List(r.Context(), user.ID)
	if err != nil {
		serverError(w, err)
		return
	}
	jsonReply(w, 200, docs)
}

func (s *Server) document(w http.ResponseWriter, r *http.Request, user postgres.User) {
	id, ok := idParam(w, r.PathValue("id"))
	if !ok {
		return
	}
	doc, err := s.resumes.Document(r.Context(), user.ID, id)
	if err != nil {
		serverError(w, err)
		return
	}
	view, err := s.resumes.Detail(r.Context(), doc)
	if err != nil {
		serverError(w, err)
		return
	}
	jsonReply(w, 200, view)
}

// Both upload routes use the same form. Only the nested route has a document ID.
func (s *Server) upload(w http.ResponseWriter, r *http.Request, user postgres.User) {
	select {
	case s.uploads <- struct{}{}:
		defer func() { <-s.uploads }()
	default:
		replyError(w, 503, "upload_busy", "有其它文件正在处理，请稍后再试")
		return
	}
	name, data, ok := readUpload(w, r)
	if !ok {
		return
	}

	var parent postgres.ResumeVersion
	if raw := r.PathValue("id"); raw != "" {
		documentID, ok := idParam(w, raw)
		if !ok {
			return
		}
		parentID := r.FormValue("parentVersionId")
		if parentID != "" {
			parentID, ok = idParam(w, parentID)
			if !ok {
				return
			}
		}
		var err error
		parent, err = s.resumes.UploadParent(r.Context(), user.ID, documentID, parentID)
		if err != nil {
			serverError(w, err)
			return
		}
	}

	ctx, span := telemetry.Tracer.Start(r.Context(), "document.upload")
	defer span.End()
	r = r.WithContext(ctx)
	renderCtx, renderSpan := telemetry.Tracer.Start(ctx, "document.render")
	start := time.Now()
	asset, err := s.renderer.Upload(renderCtx, name, data)
	telemetry.Finish(renderCtx, renderSpan, start, "document.render", err != nil)
	if errors.Is(err, render.ErrPDF) || errors.Is(err, render.ErrPages) || errors.Is(err, render.ErrUpload) || errors.Is(err, render.ErrConvert) {
		replyError(w, 422, "invalid_file", err.Error())
		return
	}
	if err != nil {
		serverError(w, err)
		return
	}
	var result any
	var versionID string
	if parent.ID == "" {
		doc, createErr := s.resumes.CreateUpload(r.Context(), user.ID, r.FormValue("title"), asset)
		result, versionID, err = doc, doc.CurrentVersionID, createErr
	} else {
		version, addErr := s.resumes.AddVersion(r.Context(), parent, asset)
		result, versionID, err = version, version.ID, addErr
	}
	if err != nil {
		s.renderer.Discard(asset)
		serverError(w, err)
		return
	}
	span.SetAttributes(attribute.String("version.id", versionID))
	if err := s.pagesQueue.QueuePages(r.Context(), versionID, len(asset.Pages)); err != nil {
		replyError(w, 503, "ocr_queue", "文件已保存，解析投递失败。请从我的简历打开后重试失败页。")
		return
	}
	jsonReply(w, http.StatusCreated, result)
}

func readUpload(w http.ResponseWriter, r *http.Request) (string, []byte, bool) {
	const maxRequest = render.MaxUpload + (256 << 10)
	r.Body = http.MaxBytesReader(w, r.Body, maxRequest)
	if err := r.ParseMultipartForm(maxRequest); err != nil {
		var tooBig *http.MaxBytesError
		if errors.As(err, &tooBig) {
			replyError(w, 413, "file_size", "文件大小不能超过 10 MB")
		} else {
			replyError(w, 400, "upload", "请上传简历文件")
		}
		return "", nil, false
	}
	defer r.MultipartForm.RemoveAll()
	file, header, err := r.FormFile("file")
	if err != nil {
		replyError(w, 400, "upload", "请上传简历文件")
		return "", nil, false
	}
	defer file.Close()
	if header.Size > render.MaxUpload {
		replyError(w, 413, "file_size", "文件大小不能超过 10 MB")
		return "", nil, false
	}
	data, err := io.ReadAll(file)
	if err != nil {
		serverError(w, err)
		return "", nil, false
	}
	return header.Filename, data, true
}

func (s *Server) withVersion(next func(http.ResponseWriter, *http.Request, postgres.ResumeVersion)) http.HandlerFunc {
	return s.auth(false, func(w http.ResponseWriter, r *http.Request, user postgres.User) {
		id, ok := idParam(w, r.PathValue("id"))
		if !ok {
			return
		}
		version, err := s.resumes.OwnedVersion(r.Context(), user.ID, id)
		if err != nil {
			serverError(w, err)
			return
		}
		next(w, r, version)
	})
}

func (s *Server) pageStates(w http.ResponseWriter, r *http.Request, version postgres.ResumeVersion) {
	updates, cancel := s.pagesQueue.Subscribe(version.ID)
	defer cancel()
	sseHeaders(w)
	controller := http.NewResponseController(w)
	pending := func(page postgres.ResumePage) bool {
		return page.OCRStatus == "queued" || page.OCRStatus == "processing"
	}
	for {
		states, err := s.resumes.PageStates(r.Context(), version.ID)
		if err != nil {
			return
		}
		if err := writeSnapshot(w, controller, states); err != nil {
			return
		}
		if !slices.ContainsFunc(states, pending) || !waitForUpdate(w, r, controller, updates) {
			return
		}
	}
}

func (s *Server) retryOCR(w http.ResponseWriter, r *http.Request, version postgres.ResumeVersion) {
	if err := s.pagesQueue.RetryOCR(r.Context(), version.ID); err != nil {
		serverError(w, err)
		return
	}
	w.WriteHeader(http.StatusNoContent)
}

func (s *Server) renameVersion(w http.ResponseWriter, r *http.Request, version postgres.ResumeVersion) {
	var input struct {
		Name string `json:"name"`
	}
	if !readJSON(w, r, &input) {
		return
	}
	name := strings.TrimSpace(input.Name)
	if utf8.RuneCountInString(name) > 40 {
		replyError(w, 400, "invalid_name", "版本名最多 40 个字符")
		return
	}
	if err := s.resumes.Rename(r.Context(), version.ID, name); err != nil {
		serverError(w, err)
		return
	}
	w.WriteHeader(http.StatusNoContent)
}

func (s *Server) file(w http.ResponseWriter, r *http.Request, version postgres.ResumeVersion) {
	dir := version.StorageKey
	key := render.PDFKey(dir)
	typ, name := "application/pdf", "resume-v"+strconv.Itoa(version.VersionNo)+".pdf"
	disposition := "inline"
	if raw := r.URL.Query().Get("pageNo"); raw != "" {
		page, err := strconv.Atoi(raw)
		if err != nil || page < 1 {
			replyError(w, 400, "invalid_page", "页码无效")
			return
		}
		key, typ, name = render.PageKey(dir, page), "image/png", "page-"+strconv.Itoa(page)+".png"
	} else if r.URL.Query().Get("format") == "html" {
		if version.Source != "ai" {
			replyError(w, 404, "no_html", "仅 AI 改稿提供 HTML")
			return
		}
		key, typ, name = render.HTMLKey(dir), "text/html; charset=utf-8", "resume-v"+strconv.Itoa(version.VersionNo)+".html"
		disposition = "attachment"
		w.Header().Set("Content-Security-Policy", "sandbox; default-src 'none'")
	} else if render.IsPhoto(version.OriginalName) || r.URL.Query().Get("original") == "1" {
		if version.Source != "upload" {
			replyError(w, 404, "no_original", "该版本没有上传原件")
			return
		}
		key, name = render.OriginalKey(dir, version.OriginalName), version.OriginalName
		typ = mime.TypeByExtension(filepath.Ext(key))
		disposition = "attachment"
	}
	if r.URL.Query().Get("download") == "1" {
		disposition = "attachment"
	}
	w.Header().Set("Content-Type", typ)
	w.Header().Set("Content-Disposition", mime.FormatMediaType(disposition, map[string]string{"filename": name}))
	// Revalidation avoids downloading immutable images again while checking ownership on every request.
	w.Header().Set("Cache-Control", "private, max-age=0, must-revalidate")
	http.ServeFile(w, r, s.renderer.Path(key))
}

func (s *Server) selectVersion(w http.ResponseWriter, r *http.Request, v postgres.ResumeVersion) {
	if err := s.resumes.SelectVersion(r.Context(), v); err != nil {
		serverError(w, err)
		return
	}
	w.WriteHeader(http.StatusNoContent)
}

func (s *Server) manageDocument(w http.ResponseWriter, r *http.Request, user postgres.User) {
	id, ok := idParam(w, r.PathValue("id"))
	if !ok {
		return
	}
	var err error
	if r.Method == http.MethodPatch {
		var input struct {
			Title string `json:"title"`
		}
		if !readJSON(w, r, &input) {
			return
		}
		err = s.resumes.RenameDocument(r.Context(), user.ID, id, input.Title)
	} else {
		err = s.resumes.Delete(r.Context(), user.ID, id, "")
	}
	if err != nil {
		serverError(w, err)
		return
	}
	w.WriteHeader(http.StatusNoContent)
}

func (s *Server) deleteVersion(w http.ResponseWriter, r *http.Request, user postgres.User) {
	id, ok := idParam(w, r.PathValue("id"))
	if !ok {
		return
	}
	if err := s.resumes.Delete(r.Context(), user.ID, "", id); err != nil {
		serverError(w, err)
		return
	}
	w.WriteHeader(http.StatusNoContent)
}
