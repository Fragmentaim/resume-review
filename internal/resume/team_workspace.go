package resume

import (
	"errors"
	"io"
	"os"
	"path/filepath"
	"strings"
)

// Only immutable source material is exposed. The storage directory also holds
// private draft manifests and must never be mounted as a whole.
func (s *Team) prepareWorkspace() error {
	s.mu.Lock()
	defer s.mu.Unlock()
	if err := os.MkdirAll(s.dir, 0700); err != nil {
		return err
	}
	original := filepath.Join(s.dir, "original")
	if _, err := os.Stat(original); errors.Is(err, os.ErrNotExist) {
		if err = s.stageOriginal(original); err != nil {
			return err
		}
	} else if err != nil {
		return err
	}
	if _, err := os.Stat(filepath.Join(s.dir, "draft")); !errors.Is(err, os.ErrNotExist) {
		return err
	}
	d, err := s.load()
	if err != nil {
		return err
	}
	return s.resetSource(d.draftSource)
}

func (s *Team) stageOriginal(dest string) error {
	dir := s.store.Path(s.version.StorageKey)
	entries, err := os.ReadDir(dir)
	if err != nil {
		return err
	}
	tmp, err := os.MkdirTemp(s.dir, "source-")
	if err != nil {
		return err
	}
	defer os.RemoveAll(tmp)
	for _, entry := range entries {
		name := entry.Name()
		if name != "resume.pdf" && !(strings.HasPrefix(name, "page-") && strings.HasSuffix(name, ".png")) {
			continue
		}
		if err := copySource(filepath.Join(dir, name), filepath.Join(tmp, name)); err != nil {
			return err
		}
	}
	return os.Rename(tmp, dest)
}

func copySource(from, to string) error {
	in, err := os.Open(from)
	if err != nil {
		return err
	}
	defer in.Close()
	out, err := os.OpenFile(to, os.O_CREATE|os.O_WRONLY|os.O_EXCL, 0600)
	if err != nil {
		return err
	}
	_, err = io.Copy(out, in)
	return errors.Join(err, out.Close())
}

func (s *Team) resetSource(src draftSource) error {
	dir := filepath.Join(s.dir, "draft")
	if err := os.MkdirAll(dir, 0700); err != nil {
		return err
	}
	root, err := os.OpenRoot(dir)
	if err != nil {
		return err
	}
	defer root.Close()
	if err = root.WriteFile("resume.html", []byte(src.HTML), 0600); err != nil {
		return err
	}
	return root.WriteFile("resume.css", []byte(src.CSS), 0600)
}

func (s *Team) workingSource() (draftSource, error) {
	root, err := os.OpenRoot(filepath.Join(s.dir, "draft"))
	if err != nil {
		return draftSource{}, err
	}
	defer root.Close()
	markup, err := root.ReadFile("resume.html")
	if err != nil {
		return draftSource{}, err
	}
	css, err := root.ReadFile("resume.css")
	return draftSource{HTML: string(markup), CSS: string(css)}, err
}

// Saving a snapshot must not discard edits made after acceptance.
func (s *Team) clearPublishedSource(published draftSource) error {
	src, err := s.workingSource()
	if err != nil || src != published {
		return err
	}
	base, err := s.originalDraft()
	if err != nil {
		return err
	}
	return s.resetSource(base.draftSource)
}
