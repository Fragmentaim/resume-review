package resume

import (
	"context"
	"encoding/json"
	"errors"
	"os"
	"path/filepath"
	"strings"

	"github.com/Fragmentaim/resume-review/internal/render"
)

type draftSource struct {
	HTML string `json:"html"`
	CSS  string `json:"css"`
}

type draft struct {
	accepted bool
	draftSource
	Revision  string       `json:"revision"`
	Preview   render.Asset `json:"preview"`
	Submitted bool         `json:"submitted"`
}

func (s *Team) path(file string) string {
	return s.store.Path(filepath.Join(s.version.StorageKey, "draft", file))
}

func (s *Team) readDraft(name string) (draft, error) {
	data, err := os.ReadFile(s.path(name))
	if err != nil {
		return draft{}, err
	}
	var d draft
	if err = json.Unmarshal(data, &d); err != nil {
		return draft{}, err
	}
	if name == "current" {
		// A commit can survive a crash or unlink failure. A published asset is never disposable.
		var published bool
		if err = s.db.Raw("SELECT EXISTS (SELECT 1 FROM resume_versions WHERE storage_key = ?)", d.Preview.ID).Scan(&published).Error; err != nil {
			return draft{}, err
		}
		if published {
			return draft{}, os.ErrNotExist
		}
		d.accepted = true
		d.Submitted = false
	}
	return d, nil
}

func (s *Team) load() (draft, error) {
	d, err := s.readDraft("candidate")
	if errors.Is(err, os.ErrNotExist) {
		return s.baseDraft()
	}
	return d, err
}

func (s *Team) baseDraft() (draft, error) {
	d, err := s.readDraft("current")
	if !errors.Is(err, os.ErrNotExist) {
		return d, err
	}
	return s.originalDraft()
}

func (s *Team) originalDraft() (draft, error) {
	d := draft{Revision: s.version.ID}
	if s.version.Source == "ai" {
		data, err := os.ReadFile(s.store.Path(render.HTMLKey(s.version.StorageKey)))
		if err != nil {
			return draft{}, err
		}
		d.HTML = string(data)
	}
	return d, nil
}

// HTML, CSS and the reviewed render reference must change atomically.
func (s *Team) persist(d draft) error {
	if err := os.MkdirAll(s.path(""), 0700); err != nil {
		return err
	}
	data, err := json.Marshal(d)
	if err != nil {
		return err
	}
	if err = os.WriteFile(s.path("writing"), data, 0600); err != nil {
		return err
	}
	return os.Rename(s.path("writing"), s.path("candidate"))
}

func (s *Team) render(ctx context.Context, role string) (content, error) {
	s.mu.Lock()
	defer s.mu.Unlock()
	d, err := s.load()
	if err != nil {
		return nil, err
	}
	src, err := s.workingSource()
	if err != nil {
		return nil, err
	}
	changed := src != d.draftSource
	if changed && d.Submitted {
		return nil, problem("用户尚未处理候选稿")
	}
	if strings.TrimSpace(src.HTML) == "" || !changed && (d.accepted || d.Revision == s.version.ID) {
		return nil, problem("还没有候选稿")
	}
	if changed || d.Preview.ID == "" {
		asset, err := s.store.Draft(ctx, src.HTML, src.CSS)
		if err != nil {
			return nil, err
		}
		next := draft{draftSource: src, Revision: asset.ID, Preview: asset}
		if err = s.persist(next); err != nil {
			s.store.Discard(asset)
			return nil, err
		}
		if !d.accepted && d.Preview.ID != "" {
			s.store.Discard(d.Preview)
		}
		d = next
	}
	pages, err := s.images(d.Preview.ID, 1, len(d.Preview.Pages))
	if err == nil && role == "reviewer" {
		s.checked = d.Revision
	}
	return pages, err
}

func (s *Team) submit() (object, error) {
	s.mu.Lock()
	defer s.mu.Unlock()
	d, err := s.load()
	if err != nil {
		return nil, err
	}
	if d.accepted || d.Preview.ID == "" || s.checked != d.Revision {
		return nil, problem("请先审阅最新渲染结果")
	}
	src, err := s.workingSource()
	if err != nil {
		return nil, err
	}
	if src != d.draftSource {
		return nil, problem("候选稿已变化，请重新渲染并审阅")
	}
	d.Submitted = true
	return object{"revision": d.Revision, "status": "pending"}, s.persist(d)
}
