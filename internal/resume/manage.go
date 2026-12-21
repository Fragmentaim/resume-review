package resume

import (
	"context"
	"errors"
	"log/slog"
	"os"
	"strings"
	"unicode/utf8"

	"github.com/Fragmentaim/resume-review/internal/postgres"
	"github.com/google/uuid"
	"gorm.io/gorm"
	"gorm.io/gorm/clause"
)

func (s *Service) RenameDocument(ctx context.Context, owner, id, title string) error {
	title = strings.TrimSpace(title)
	if title == "" || utf8.RuneCountInString(title) > 120 {
		return problem("简历名称应为 1 至 120 个字符")
	}
	q := s.db.WithContext(ctx).Model(&postgres.ResumeDocument{}).Where("owner_id = ? AND id = ?", owner, id).Update("title", title)
	if q.Error != nil {
		return q.Error
	}
	if q.RowsAffected == 0 {
		return gorm.ErrRecordNotFound
	}
	return nil
}

func (s *Service) Delete(ctx context.Context, owner, docID, versionID string) error {
	var removed []postgres.ResumeVersion
	err := s.db.WithContext(ctx).Transaction(func(tx *gorm.DB) error {
		var doc postgres.ResumeDocument
		q := tx.Clauses(clause.Locking{Strength: "UPDATE"}).Where("owner_id = ?", owner)
		if versionID != "" {
			q = q.Where("id = (?)", tx.Model(&postgres.ResumeVersion{}).Select("document_id").Where("id = ?", versionID))
		} else {
			q = q.Where("id = ?", docID)
		}
		if err := q.Take(&doc).Error; err != nil {
			return err
		}
		if err := tx.Where("document_id = ?", doc.ID).Order("version_no DESC").Find(&removed).Error; err != nil {
			return err
		}
		if versionID != "" {
			var target postgres.ResumeVersion
			var next string
			for _, v := range removed {
				if v.ID == versionID {
					target = v
				} else if next == "" {
					next = v.ID
				}
			}
			if target.ID == "" {
				return gorm.ErrRecordNotFound
			}
			if next == "" {
				return problem("只剩一个版本，请在简历库删除整份简历")
			}
			if err := tx.Model(&postgres.ResumeVersion{}).Where("parent_version_id = ?", versionID).Update("parent_version_id", target.ParentVersionID).Error; err != nil {
				return err
			}
			if doc.CurrentVersionID == versionID {
				doc.CurrentVersionID = next
				if target.ParentVersionID != nil {
					doc.CurrentVersionID = *target.ParentVersionID
				}
			}
			if err := tx.Model(&doc).Update("current_version_id", doc.CurrentVersionID).Error; err != nil {
				return err
			}
			removed = []postgres.ResumeVersion{target}
		}
		ids := make([]string, len(removed))
		for i, v := range removed {
			ids[i] = v.ID
		}
		for _, model := range []any{&annotation{}, &jobMatch{}, &postgres.ResumePage{}} {
			if err := tx.Where("version_id IN ?", ids).Delete(model).Error; err != nil {
				return err
			}
		}
		if err := tx.Delete(&removed).Error; err != nil {
			return err
		}
		if versionID == "" {
			return tx.Delete(&doc).Error
		}
		return nil
	})
	if err != nil {
		return err
	}
	var cleanup error
	for _, v := range removed {
		if err := s.release(v); err != nil {
			slog.Error("清理已删除版本", "version", v.ID, "error", err)
			cleanup = problem("记录已删除，但文件清理未完成，请刷新并联系管理员")
		}
	}
	return cleanup
}

func (s *Service) release(v postgres.ResumeVersion) error {
	t := s.TeamFor(v)
	t.launch.Lock()
	defer t.launch.Unlock()
	t.deleted = true
	if t.closeGateway != nil {
		t.closeGateway()
	}
	t.notify()
	s.teams.mu.Lock()
	delete(s.teams.sessions, v.ID)
	s.teams.mu.Unlock()
	t.mu.Lock()
	defer t.mu.Unlock()
	var result error
	if _, err := os.Stat(t.dir); err == nil {
		result = t.launcher(context.Background(), "purge "+v.ID)
	} else if !errors.Is(err, os.ErrNotExist) {
		result = err
	}
	keys := []string{v.StorageKey}
	for _, name := range []string{"current", "candidate"} {
		d, err := t.readDraft(name)
		if errors.Is(err, os.ErrNotExist) {
			continue
		}
		if err != nil {
			return errors.Join(result, err)
		}
		keys = append(keys, d.Preview.ID)
	}
	for _, key := range keys {
		if _, err := uuid.Parse(key); err != nil {
			return errors.Join(result, err)
		}
		result = errors.Join(result, os.RemoveAll(t.store.Path(key)))
	}
	return result
}
