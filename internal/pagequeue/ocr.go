package pagequeue

import (
	"context"
	"encoding/json"
	"errors"
	"sync"
	"time"

	amqp "github.com/rabbitmq/amqp091-go"
	"gorm.io/gorm"

	"github.com/Fragmentaim/resume-review/internal/ocr"
	"github.com/Fragmentaim/resume-review/internal/postgres"
	"github.com/Fragmentaim/resume-review/internal/render"
	"github.com/Fragmentaim/resume-review/internal/telemetry"
	"go.opentelemetry.io/otel/attribute"
	"go.opentelemetry.io/otel/trace"
)

type PageParser interface {
	Submit(ctx context.Context, path string, photo bool) (string, error)
	Wait(ctx context.Context, jobID string, page int) (ocr.Result, error)
}

type Service struct {
	db         *gorm.DB
	renderer   *render.Service
	parser     PageParser
	events     listeners
	conn       *amqp.Connection
	publish    func(context.Context, string, []byte) error
	workers    sync.WaitGroup
	cancelWork context.CancelFunc
}

func New(db *gorm.DB, renderer *render.Service, parser PageParser) *Service {
	return &Service{db: db, renderer: renderer, parser: parser, events: newListeners()}
}

func (s *Service) recoverTasks(ctx context.Context) error {
	return s.db.WithContext(ctx).Model(&postgres.ResumePage{}).Where("ocr_status = 'processing'").Update("ocr_status", "queued").Error
}

type pageTask struct {
	postgres.ResumePage
	StorageKey   string
	OriginalName string
}

func (s *Service) QueuePages(ctx context.Context, id string, pageCount int) error {
	numbers := make([]int, pageCount)
	for i := range numbers {
		numbers[i] = i + 1
	}
	return s.enqueue(ctx, id, numbers)
}

func (s *Service) RetryOCR(ctx context.Context, id string) error {
	var numbers []int
	if err := s.db.WithContext(ctx).Raw("UPDATE resume_pages SET ocr_status='queued',ocr_job_id='' WHERE version_id=? AND ocr_status='failed' RETURNING page_no", id).Scan(&numbers).Error; err != nil {
		return err
	}
	return s.enqueue(ctx, id, numbers)
}

func (s *Service) enqueue(ctx context.Context, id string, numbers []int) error {
	ctx = context.WithoutCancel(ctx)
	var failed error
	for _, no := range numbers {
		if err := s.publishPage(ctx, pageJob{VersionID: id, PageNo: no}); err != nil {
			failed = errors.Join(failed, err, s.db.WithContext(ctx).Model(&postgres.ResumePage{}).
				Where("version_id=? AND page_no=? AND ocr_status='queued'", id, no).Update("ocr_status", "failed").Error)
		}
	}
	if failed != nil {
		s.events.notify(id)
		return failed
	}
	return nil
}

func (s *Service) handlePage(ctx context.Context, body []byte) error {
	var job pageJob
	if err := json.Unmarshal(body, &job); err != nil {
		return err
	}
	var task pageTask
	q := s.db.WithContext(ctx).Raw(`UPDATE resume_pages p SET ocr_status='processing'
 FROM resume_versions v WHERE p.version_id=v.id AND p.version_id=? AND p.page_no=? AND p.ocr_status='queued'
 RETURNING p.*,v.storage_key,v.original_name`, job.VersionID, job.PageNo).Scan(&task)
	if q.Error != nil || q.RowsAffected == 0 {
		return q.Error
	}
	timed, cancel := context.WithTimeout(ctx, 5*time.Minute)
	defer cancel()
	page := &task.ResumePage
	timed, span := telemetry.Tracer.Start(timed, "ocr.page", trace.WithSpanKind(trace.SpanKindConsumer), trace.WithAttributes(attribute.String("version.id", job.VersionID), attribute.Int("page", job.PageNo), attribute.Int("attempt", job.Attempt+1)))
	start := time.Now()
	err := s.parsePage(timed, page, render.PageKey(task.StorageKey, page.PageNo), render.IsPhoto(task.OriginalName))
	telemetry.Finish(timed, span, start, "ocr.page", err != nil)
	if ctx.Err() != nil {
		return ctx.Err()
	}
	db := s.db.WithContext(ctx).Model(page)
	if err != nil && job.Attempt < len(delays) && (errors.Is(err, ocr.ErrTemporary) || errors.Is(err, context.DeadlineExceeded)) {
		if err := db.Update("ocr_status", "queued").Error; err != nil {
			return err
		}
		job.Attempt++
		err = s.publishPage(trace.ContextWithSpan(ctx, span), job)
		if err == nil {
			return nil
		}
	}
	if err != nil {
		if update := db.Update("ocr_status", "failed").Error; update != nil {
			return errors.Join(update, err)
		}
	} else {
		page.OCRStatus = "succeeded"
		if err := db.Select("OCRStatus", "OCRBlocks", "Width", "Height").Updates(page).Error; err != nil {
			return err
		}
	}
	s.events.notify(page.VersionID)
	return err
}

func (s *Service) parsePage(ctx context.Context, page *postgres.ResumePage, key string, photo bool) error {
	if page.OCRJobID == "" {
		id, err := s.parser.Submit(ctx, s.renderer.Path(key), photo)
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
		if err := s.renderer.RotatePhoto(key, result.Angle); err != nil {
			return err
		}
		if result.Angle == 90 || result.Angle == 270 {
			page.Width, page.Height = page.Height, page.Width
		}
	}
	page.OCRBlocks = result.Blocks
	return nil
}
