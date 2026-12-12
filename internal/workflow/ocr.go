package workflow

import (
	"context"
	"errors"
	"fmt"
	"log/slog"
	"time"

	"github.com/Fragmentaim/resume-review/internal/ocr"
	"github.com/Fragmentaim/resume-review/internal/postgres"
	"gorm.io/gorm"
)

type PageParser interface {
	Submit(ctx context.Context, path string, photo bool) (string, error)
	Wait(ctx context.Context, jobID string, page int) (ocr.Result, error)
}

type failedPage int

func (p failedPage) Error() string {
	return fmt.Sprintf("第 %d 页解析失败，请重试解析后重新发起评审。", p)
}
func (p failedPage) PublicMessage() string { return p.Error() }

type pageTask struct {
	postgres.ResumePage
	Photo bool
}

// Claim only the next page. No transaction stays open while Paddle processes it.
func (s *Service) claimPage(ctx context.Context) (pageTask, error) {
	var task pageTask
	q := s.db.WithContext(ctx).Raw(`
        WITH next AS (
            SELECT p.version_id, p.page_no, v.pdf_key = '' AS photo
            FROM resume_pages p JOIN resume_versions v ON p.version_id = v.id
            WHERE p.ocr_status = 'queued'
            ORDER BY v.created_at, p.page_no
            LIMIT 1 FOR UPDATE OF p SKIP LOCKED
        )
        UPDATE resume_pages p SET ocr_status = 'running'
        FROM next WHERE p.version_id = next.version_id AND p.page_no = next.page_no
        RETURNING p.*, next.photo`).Scan(&task)
	if q.Error != nil {
		return task, q.Error
	}
	if q.RowsAffected == 0 {
		return task, gorm.ErrRecordNotFound
	}
	return task, nil
}

func (s *Service) ocrWorker(ctx context.Context) {
	for ctx.Err() == nil {
		task, err := s.claimPage(ctx)
		if err == nil {
			s.processPage(ctx, task)
			continue
		}
		if !errors.Is(err, gorm.ErrRecordNotFound) && ctx.Err() == nil {
			slog.Error("领取解析任务失败", "error", err)
		}
		select {
		case <-ctx.Done():
			return
		case <-time.After(time.Second):
		}
	}
}

func (s *Service) processPage(ctx context.Context, task pageTask) {
	page := &task.ResumePage
	logger := slog.With("versionId", page.VersionID, "page", page.PageNo)
	timed, cancel := context.WithTimeout(ctx, 5*time.Minute)
	defer cancel()
	err := s.parsePage(timed, page, task.Photo)
	// Startup will resume the submitted job.
	if ctx.Err() != nil {
		return
	}
	db := s.db.WithContext(ctx).Model(page)
	if err != nil {
		logger.Error("页面解析失败", "error", err)
		err = db.Update("ocr_status", "failed").Error
	} else {
		page.OCRStatus = "succeeded"
		err = db.Select("OCRStatus", "OCRBlocks", "ImageKey", "Width", "Height").Updates(page).Error
	}
	if err != nil {
		logger.Error("保存解析状态失败", "error", err)
		return
	}
	s.signalWorker()
}

func (s *Service) parsePage(ctx context.Context, page *postgres.ResumePage, photo bool) error {
	if page.OCRJobID == "" {
		id, err := s.parser.Submit(ctx, s.renderer.Path(page.ImageKey), photo)
		if err != nil {
			return err
		}
		page.OCRJobID = id
		if err := s.db.WithContext(ctx).Model(page).Update("ocr_job_id", id).Error; err != nil {
			return err
		}
	}
	result, err := s.parser.Wait(ctx, page.OCRJobID, page.PageNo)
	if err != nil {
		return err
	}
	if result.Angle != 0 {
		key, err := s.renderer.RotatePhoto(page.ImageKey, result.Angle)
		if err != nil {
			return err
		}
		page.ImageKey = key
		if result.Angle == 90 || result.Angle == 270 {
			page.Width, page.Height = page.Height, page.Width
		}
	}
	page.OCRBlocks = result.Blocks
	return nil
}
