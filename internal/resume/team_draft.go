package resume

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"os"
	"path/filepath"
	"strings"

	"github.com/Fragmentaim/resume-review/internal/render"
	"github.com/google/uuid"
	"golang.org/x/net/html"
)

type change struct {
	Revision string `json:"revision"`
	HTML     string `json:"html"`
	CSS      string `json:"css"`
}

type draft struct {
	accepted bool
	change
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
	for _, name := range []string{"candidate", "current"} {
		d, err := s.readDraft(name)
		if errors.Is(err, os.ErrNotExist) {
			continue
		}
		if err != nil {
			return draft{}, err
		}
		return d, nil
	}
	d := draft{change: change{Revision: s.version.ID}}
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

func (s *Team) read() (change, error) {
	s.mu.Lock()
	defer s.mu.Unlock()
	d, err := s.load()
	return d.change, err
}

type fileEdit struct {
	Revision string  `json:"revision"`
	HTML     string  `json:"html"`
	CSS      *string `json:"css"`
}

func (s *Team) write(role string, edit fileEdit) (object, error) {
	s.mu.Lock()
	defer s.mu.Unlock()
	d, err := s.load()
	if err != nil {
		return nil, err
	}
	if d.Submitted {
		return nil, problem("用户尚未处理候选稿")
	}
	if edit.Revision != d.Revision {
		return nil, problem("草稿已变化，请重新读取")
	}
	if role == "editor" && (edit.CSS != nil || d.HTML == "" || structure(edit.HTML) != structure(d.HTML)) {
		return nil, problem("编辑师只能修改已有正文，首次还原和样式修改请交给视觉设计师")
	}
	if edit.HTML != "" {
		d.HTML = edit.HTML
	}
	if edit.CSS != nil {
		d.CSS = *edit.CSS
	}
	if strings.TrimSpace(d.HTML) == "" || edit.HTML == "" && edit.CSS == nil {
		return nil, problem("缺少草稿内容")
	}
	old := d.Preview
	d.Preview = render.Asset{}
	d.Revision = uuid.NewString()
	if err = s.persist(d); err != nil {
		return nil, err
	}
	if !d.accepted && old.ID != "" {
		s.store.Discard(old)
	}
	return object{"revision": d.Revision}, nil
}

func (s *Team) render(ctx context.Context, role string) (content, error) {
	s.mu.Lock()
	defer s.mu.Unlock()
	d, err := s.load()
	if err != nil {
		return nil, err
	}
	if d.accepted || d.Revision == s.version.ID {
		return nil, problem("还没有候选稿")
	}
	if d.Preview.ID == "" {
		d.Preview, err = s.store.Draft(ctx, d.HTML, d.CSS)
		if err != nil {
			return nil, err
		}
		if err = s.persist(d); err != nil {
			s.store.Discard(d.Preview)
			return nil, err
		}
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
	d.Submitted = true
	return object{"revision": d.Revision, "status": "pending"}, s.persist(d)
}

// Text may change, but all tags, attributes, styles and scripts must stay byte-identical.
func structure(markup string) string {
	z := html.NewTokenizer(strings.NewReader(markup))
	var out bytes.Buffer
	var raw bool
	for {
		kind := z.Next()
		if kind == html.ErrorToken {
			return out.String()
		}
		if kind != html.TextToken || raw {
			out.Write(z.Raw())
		}
		if kind == html.EndTagToken {
			raw = false
		}
		if kind == html.StartTagToken {
			name, _ := z.TagName()
			raw = string(name) == "style" || string(name) == "script"
		}
	}
}
