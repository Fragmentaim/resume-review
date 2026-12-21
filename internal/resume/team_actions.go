package resume

import (
	"context"
	"errors"
	"log/slog"
	"os"

	"github.com/Fragmentaim/resume-review/internal/postgres"
	"github.com/Fragmentaim/resume-review/internal/render"
	"gorm.io/gorm"
)

func (s *Team) Ignore(ctx context.Context, id string, ignored bool) error {
	result := s.db.WithContext(ctx).Model(&annotation{}).Where("id = ? AND version_id = ?", id, s.version.ID).Update("ignored", ignored)
	if result.Error != nil {
		return result.Error
	}
	if result.RowsAffected == 0 {
		return gorm.ErrRecordNotFound
	}
	s.notify()
	return nil
}

func (s *Team) Preview(revision string, page int) (*os.File, error) {
	s.mu.Lock()
	defer s.mu.Unlock()
	d, err := s.load()
	if err != nil {
		return nil, err
	}
	if revision != d.Revision || page < 1 || page > len(d.Preview.Pages) {
		return nil, gorm.ErrRecordNotFound
	}
	return os.Open(s.store.Path(render.PageKey(d.Preview.ID, page)))
}

func (s *Team) Decide(revision string, accept bool) error {
	s.mu.Lock()
	defer s.mu.Unlock()
	d, err := s.load()
	if err != nil {
		return err
	}
	if d.Revision != revision || !d.Submitted {
		return problem("当前没有这份待确认的候选稿")
	}
	old := d.Preview
	if accept {
		previous, err := s.readDraft("current")
		if err != nil && !errors.Is(err, os.ErrNotExist) {
			return err
		}
		old = previous.Preview
		if err = s.resetSource(d.draftSource); err != nil {
			return err
		}
		if err = os.Rename(s.path("candidate"), s.path("current")); err != nil {
			return err
		}
	} else {
		base, err := s.baseDraft()
		if err != nil {
			return err
		}
		if err = s.resetSource(base.draftSource); err != nil {
			return err
		}
		if err = os.Remove(s.path("candidate")); err != nil {
			return err
		}
	}
	if old.ID != "" {
		s.store.Discard(old)
	}
	s.notify()
	return nil
}

func (s *Team) Commit(ctx context.Context, revision string) (postgres.ResumeVersion, error) {
	s.mu.Lock()
	defer s.mu.Unlock()
	var v postgres.ResumeVersion
	d, err := s.load()
	if err != nil {
		return v, err
	}
	if d.Revision != revision || !d.accepted || d.Preview.ID == "" {
		return v, problem("请先采纳候选稿")
	}

	err = s.db.WithContext(ctx).Transaction(func(tx *gorm.DB) error {
		var err error
		v, err = appendVersion(tx, s.version, d.Preview, "ai")
		return err
	})
	if err != nil {
		return v, err
	}
	if err = s.clearPublishedSource(d.draftSource); err != nil {
		slog.Error("版本已创建，工作目录清理失败", "version", v.ID, "error", err)
	}
	if err = os.Remove(s.path("current")); err != nil {
		slog.Error("版本已创建，草稿清理失败", "version", v.ID, "error", err)
	}
	s.notify()
	return v, nil
}

func IsInvalid(err error) bool { var p problem; return errors.As(err, &p) }
