package httpapi

import (
	"errors"
	"mime"
	"net/http"
	"strconv"

	"github.com/Fragmentaim/resume-review/internal/postgres"
	"github.com/Fragmentaim/resume-review/internal/render"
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

func (s *Server) createDocument(w http.ResponseWriter, r *http.Request, user postgres.User) {
	s.handleUpload(w, r, func() uploadSave {
		title := r.FormValue("title")
		return func(asset render.Asset, name string) error {
			doc, err := s.resumes.CreateUpload(r.Context(), user.ID, title, name, asset)
			if err == nil {
				jsonReply(w, 201, doc)
			}
			return err
		}
	})
}

func (s *Server) uploadVersion(w http.ResponseWriter, r *http.Request, user postgres.User) {
	id, ok := idParam(w, r.PathValue("id"))
	if !ok {
		return
	}
	doc, err := s.resumes.Document(r.Context(), user.ID, id)
	if err != nil {
		serverError(w, err)
		return
	}
	s.handleUpload(w, r, func() uploadSave {
		parentID := r.FormValue("parentVersionId")
		if parentID != "" {
			var ok bool
			parentID, ok = idParam(w, parentID)
			if !ok {
				return nil
			}
		}
		parent, err := s.resumes.PreparedParent(r.Context(), doc.ID, parentID)
		if err != nil {
			serverError(w, err)
			return nil
		}
		return func(asset render.Asset, _ string) error {
			version, err := s.resumes.AddVersion(r.Context(), parent, asset)
			if err == nil {
				jsonReply(w, 201, version)
			}
			return err
		}
	})
}

type uploadSave func(render.Asset, string) error

func (s *Server) handleUpload(w http.ResponseWriter, r *http.Request, prepare func() uploadSave) {
	select {
	case s.uploads <- struct{}{}:
		defer func() { <-s.uploads }()
	default:
		replyError(w, 503, "upload_busy", "有其它 PDF 正在处理，请稍后再试")
		return
	}
	const maxRequest = render.MaxUpload + (256 << 10)
	r.Body = http.MaxBytesReader(w, r.Body, maxRequest)
	err := r.ParseMultipartForm(maxRequest)
	if err != nil {
		var tooBig *http.MaxBytesError
		if errors.As(err, &tooBig) {
			replyError(w, 413, "file_size", "PDF 大小不能超过 10 MB")
			return
		}
		replyError(w, 400, "upload", "请上传 PDF 文件")
		return
	}
	defer r.MultipartForm.RemoveAll()
	file, header, err := r.FormFile("file")
	if err != nil {
		replyError(w, 400, "upload", "请上传 PDF 文件")
		return
	}
	defer file.Close()
	if header.Size > render.MaxUpload {
		replyError(w, 413, "file_size", "PDF 大小不能超过 10 MB")
		return
	}
	save := prepare()
	if save == nil {
		return
	}
	asset, err := s.renderer.Upload(r.Context(), file)
	if errors.Is(err, render.ErrPDF) || errors.Is(err, render.ErrPages) {
		replyError(w, 422, "invalid_pdf", err.Error())
		return
	}
	if err != nil {
		serverError(w, err)
		return
	}
	if err := save(asset, header.Filename); err != nil {
		s.renderer.Discard(asset)
		serverError(w, err)
	}
}

func (s *Server) file(w http.ResponseWriter, r *http.Request, user postgres.User) {
	id, ok := idParam(w, r.PathValue("id"))
	if !ok {
		return
	}
	version, err := s.resumes.OwnedVersion(r.Context(), user.ID, id)
	if err != nil {
		serverError(w, err)
		return
	}
	key := version.PDFKey
	typ, name := "application/pdf", "resume-v"+strconv.Itoa(version.VersionNo)+".pdf"
	if raw := r.URL.Query().Get("pageNo"); raw != "" {
		page, err := strconv.Atoi(raw)
		if err != nil || page < 1 {
			replyError(w, 400, "invalid_page", "页码无效")
			return
		}
		asset, err := s.resumes.Page(r.Context(), id, page)
		if err != nil {
			serverError(w, err)
			return
		}
		key, typ, name = asset.ImageKey, "image/png", "page-"+raw+".png"
	}
	disposition := "inline"
	if r.URL.Query().Get("download") == "1" {
		disposition = "attachment"
	}
	w.Header().Set("Content-Type", typ)
	w.Header().Set("Content-Disposition", mime.FormatMediaType(disposition, map[string]string{"filename": name}))
	// Revalidation avoids downloading immutable images again while checking ownership on every request.
	w.Header().Set("Cache-Control", "private, max-age=0, must-revalidate")
	http.ServeFile(w, r, s.renderer.Path(key))
}
