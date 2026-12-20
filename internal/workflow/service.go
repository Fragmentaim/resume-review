package workflow

import (
	"context"
	"database/sql"
	"encoding/json"
	"errors"
	"fmt"
	"log/slog"
	"strings"
	"sync"
	"time"

	"github.com/Fragmentaim/resume-review/internal/postgres"
	"github.com/Fragmentaim/resume-review/internal/render"
	"github.com/Fragmentaim/resume-review/internal/resume"
	"github.com/Fragmentaim/resume-review/internal/telemetry"
	"github.com/google/uuid"
	amqp "github.com/rabbitmq/amqp091-go"
	"go.opentelemetry.io/otel/attribute"
	"go.opentelemetry.io/otel/trace"
	"gorm.io/gorm"
	"gorm.io/gorm/clause"
)

type Service struct {
	db         *gorm.DB
	resumes    *resume.Service
	renderer   *render.Service
	engine     Engine
	parser     PageParser
	archive    *telemetry.Archive
	events     listeners
	drafts     listeners
	previews   map[string]map[string]string
	conn       *amqp.Connection
	publish    func(context.Context, string, []byte) error
	workers    sync.WaitGroup
	cancelWork context.CancelFunc
}

type Snapshot struct {
	postgres.WorkflowRun
	Findings []postgres.ReviewFinding `json:"findings"`
}

func New(db *gorm.DB, resumes *resume.Service, renderer *render.Service, engine Engine, parser PageParser, archive *telemetry.Archive) *Service {
	return &Service{
		db: db, resumes: resumes, renderer: renderer, engine: engine, parser: parser, archive: archive,
		events: newListeners(), drafts: newListeners(), previews: make(map[string]map[string]string),
	}
}

func (s *Service) Submit(ctx context.Context, run postgres.WorkflowRun, documentID string) error {
	run.ReviewContext = strings.TrimSpace(run.ReviewContext)
	run.Status = "queued"
	created := false
	err := s.db.WithContext(ctx).Transaction(func(tx *gorm.DB) error {
		insert := tx.Clauses(clause.OnConflict{DoNothing: true}).Create(&run)
		if insert.Error != nil {
			return insert.Error
		}
		if insert.RowsAffected == 0 {
			var saved postgres.WorkflowRun
			if err := tx.Where("id = ?", run.ID).Take(&saved).Error; err != nil {
				return err
			}
			if run.VersionID != saved.VersionID || run.Kind != saved.Kind || run.ReviewContext != saved.ReviewContext || !sameID(run.SourceReviewRunID, saved.SourceReviewRunID) {
				return ErrConflict
			}
			return nil
		}
		created = true
		if err := appendEvent(tx, &run, event{"type": "RUN_STARTED", "runId": run.ID, "threadId": documentID}); err != nil {
			return err
		}
		return tx.Model(&run).Update("last_event_seq", run.LastEventSeq).Error
	})
	if err != nil || !created {
		return err
	}
	return s.dispatch(context.WithoutCancel(ctx), run.VersionID)
}

func sameID(a, b *string) bool {
	if a == nil || b == nil {
		return a == nil && b == nil
	}
	return *a == *b
}

// Called after a run commits and after each OCR completion. When submissions
// race, only the conditional claim below can start a run.
func (s *Service) dispatch(ctx context.Context, version string) error {
	var ids []string
	err := s.db.WithContext(ctx).Model(&postgres.WorkflowRun{}).
		Where("version_id = ? AND status = 'queued'", version).
		Where("NOT EXISTS (SELECT 1 FROM resume_pages WHERE version_id = ? AND ocr_status IN ('queued','processing'))", version).
		Pluck("id", &ids).Error
	if err != nil {
		return err
	}
	var failures error
	for _, id := range ids {
		if err := s.publish(ctx, runs, []byte(id)); err != nil {
			failures = errors.Join(failures, err, s.fail(context.WithoutCancel(ctx), id, "投递失败，请重新发起。"))
		}
	}
	return failures
}

func (s *Service) Owned(ctx context.Context, owner, id string) (postgres.WorkflowRun, error) {
	var run postgres.WorkflowRun
	db := s.db.WithContext(ctx)
	documents := db.Model(&postgres.ResumeDocument{}).Select("id").Where("owner_id = ?", owner)
	versions := db.Model(&postgres.ResumeVersion{}).Select("id").Where("document_id IN (?)", documents)
	err := db.Where("id = ? AND version_id IN (?)", id, versions).Take(&run).Error
	return run, err
}

func (s *Service) Snapshot(ctx context.Context, id string) (Snapshot, error) {
	view := Snapshot{Findings: []postgres.ReviewFinding{}}
	err := s.db.WithContext(ctx).Transaction(func(tx *gorm.DB) error {
		if err := tx.Where("id = ?", id).Take(&view.WorkflowRun).Error; err != nil {
			return err
		}
		return tx.Where("run_id = ?", id).Order("created_at, id").Find(&view.Findings).Error
	}, &sql.TxOptions{Isolation: sql.LevelRepeatableRead, ReadOnly: true})
	return view, err
}

func (s *Service) recoverTasks(ctx context.Context) error {
	var interrupted []string
	if err := s.db.WithContext(ctx).Model(&postgres.WorkflowRun{}).Where("status = ?", "processing").Pluck("id", &interrupted).Error; err != nil {
		return err
	}
	for _, id := range interrupted {
		if err := s.fail(ctx, id, "服务重启中断了任务，请重新发起"); err != nil {
			return err
		}
	}
	// RabbitMQ redelivers unacknowledged pages. Keep the Paddle job ID.
	return s.db.WithContext(ctx).Model(&postgres.ResumePage{}).Where("ocr_status = 'processing'").Update("ocr_status", "queued").Error
}

func (s *Service) handleRun(ctx context.Context, body []byte) error {
	var run postgres.WorkflowRun
	q := s.db.WithContext(ctx).Model(&run).Clauses(clause.Returning{}).
		Where("id = ? AND status = 'queued'", string(body)).
		Updates(map[string]any{"status": "processing", "started_at": time.Now()})
	if q.Error != nil || q.RowsAffected == 0 {
		return q.Error
	}
	return s.execute(ctx, run)
}

func (s *Service) execute(parent context.Context, run postgres.WorkflowRun) error {
	label := attribute.String("kind", run.Kind)
	parent, span := telemetry.Tracer.Start(parent, "workflow."+run.Kind, trace.WithSpanKind(trace.SpanKindConsumer), trace.WithAttributes(label, attribute.String("run.id", run.ID), attribute.String("version.id", run.VersionID)))
	span.SetAttributes(attribute.Float64("workflow.wait_seconds", time.Since(run.CreatedAt).Seconds()))
	ctx, cancel := context.WithTimeout(parent, 8*time.Minute)
	defer cancel()
	ctx = s.archive.Bind(ctx, run.ID)
	version, err := s.resumes.WithPages(ctx, run.VersionID)
	defer func() { telemetry.Finish(ctx, span, run.CreatedAt, "workflow", err != nil, label) }()
	var input Input
	if err == nil {
		input, err = s.prepare(run, version)
	}
	if err == nil {
		switch run.Kind {
		case "review":
			err = s.review(ctx, run, input)
		case "revise":
			err = s.revise(ctx, run, input)
		default:
			err = fmt.Errorf("invalid workflow kind %q", run.Kind)
		}
	}
	if err != nil {
		slog.Error("任务失败", "runId", run.ID, "error", err)
		final, done := context.WithTimeout(context.Background(), 5*time.Second)
		defer done()
		message := "任务未完成，可以重新运行。"
		if parent.Err() != nil {
			message = "服务停止中断了任务，请重新发起。"
		} else if errors.Is(err, context.DeadlineExceeded) {
			message = "任务执行超时，请重试。"
		} else {
			var public interface{ PublicMessage() string }
			if errors.As(err, &public) {
				message = public.PublicMessage()
			}
		}
		return s.fail(final, run.ID, message)
	}
	return nil
}

func (s *Service) review(ctx context.Context, run postgres.WorkflowRun, input Input) error {
	roles := []string{Layout, Content}
	if run.ReviewContext != "" {
		roles = append(roles, Job)
	}
	result := make(chan error, len(roles))
	for _, role := range roles {
		go func() {
			if err := s.step(ctx, run.ID, role, true); err != nil {
				result <- err
				return
			}
			submit := func(toolCtx context.Context, finding Finding) error {
				return s.addFinding(toolCtx, run.ID, role, finding)
			}
			err := s.engine.Review(ctx, role, input, submit)
			if err == nil {
				err = s.step(ctx, run.ID, role, false)
			}
			result <- err
		}()
	}
	var failure error
	for range roles {
		failure = errors.Join(failure, <-result)
	}
	if failure != nil {
		return failure
	}
	view, err := s.Snapshot(ctx, run.ID)
	if err != nil {
		return err
	}
	scores, err := calculateScores(view.Findings)
	if err != nil {
		return err
	}
	data, err := json.Marshal(scores)
	if err != nil {
		return err
	}
	return s.change(ctx, run.ID, func(tx *gorm.DB, stored *postgres.WorkflowRun) error {
		stored.Scores = data
		return complete(tx, stored, input.Version.DocumentID, event{"scores": scores})
	})
}

func (s *Service) revise(ctx context.Context, run postgres.WorkflowRun, input Input) error {
	source, err := s.Snapshot(ctx, *run.SourceReviewRunID)
	if err != nil {
		return err
	}
	if err := s.step(ctx, run.ID, Revision, true); err != nil {
		return err
	}
	input.ReviewContext = source.ReviewContext
	input.Findings = source.Findings
	asset, err := s.engine.Revise(ctx, input,
		func(ctx context.Context, count int) error {
			return s.Emit(ctx, run.ID, event{"type": "CUSTOM", "name": "resume.rendered", "value": map[string]int{"pageCount": count}})
		})
	if err != nil {
		return err
	}
	var created postgres.ResumeVersion
	err = s.change(ctx, run.ID, func(tx *gorm.DB, stored *postgres.WorkflowRun) error {
		created, err = resume.AppendVersion(tx, input.Version, asset, "ai")
		if err != nil {
			return err
		}
		stored.ResultVersionID = &created.ID
		if err := appendEvent(tx, stored, event{"type": "STEP_FINISHED", "stepName": Revision}); err != nil {
			return err
		}
		return complete(tx, stored, input.Version.DocumentID, event{"versionId": created.ID, "versionNo": created.VersionNo})
	})
	if err != nil {
		s.renderer.Discard(asset)
		return err
	}
	// The version and its successful run are already committed. A rejected
	// page is shown as retryable on the new version.
	if err := s.QueuePages(ctx, created.ID, len(asset.Pages)); err != nil {
		slog.Error("改稿解析投递失败", "versionId", created.ID, "error", err)
	}
	return nil
}

func (s *Service) prepare(run postgres.WorkflowRun, version postgres.ResumeVersion) (Input, error) {
	input := Input{RunID: run.ID, Version: version, ReviewContext: run.ReviewContext, Paragraphs: make(map[string]Paragraph)}
	input.Preview = func(role, text string) { s.setPreview(run.ID, role, text) }
	input.Report = func(ctx context.Context, activity Activity) error {
		return s.Emit(ctx, run.ID, event{"type": "CUSTOM", "name": "resume.activity", "value": activity})
	}
	keys := make([]string, 0, len(version.Pages))
	var index strings.Builder
	for _, page := range version.Pages {
		if page.OCRStatus != "succeeded" {
			return Input{}, failedPage(page.PageNo)
		}
		keys = append(keys, render.PageKey(version.StorageKey, page.PageNo))
		for _, block := range page.OCRBlocks {
			fmt.Fprintf(&index, "%s [%s] %s\n", block.ID, block.Label, strings.Join(strings.Fields(block.Text), " "))
			input.Paragraphs[block.ID] = Paragraph{Location: Location{BlockID: block.ID, PageNo: page.PageNo, Quad: block.Quad}, Text: block.Text}
		}
	}
	input.Index = index.String()
	images, err := s.renderer.ModelImages(keys)
	input.Images = images
	return input, err
}

func (s *Service) step(ctx context.Context, id, role string, start bool) error {
	typ := "STEP_FINISHED"
	if start {
		typ = "STEP_STARTED"
	}
	return s.Emit(ctx, id, event{"type": typ, "stepName": role})
}

func (s *Service) addFinding(ctx context.Context, id, role string, finding Finding) error {
	data, err := json.Marshal(finding)
	if err != nil {
		return err
	}
	row := postgres.ReviewFinding{ID: uuid.NewString(), RunID: id, Agent: role, DeductPoints: finding.DeductPoints, Payload: data}
	return s.change(ctx, id, func(tx *gorm.DB, run *postgres.WorkflowRun) error {
		if err := tx.Create(&row).Error; err != nil {
			return err
		}
		return appendEvent(tx, run, event{"type": "CUSTOM", "name": "resume.finding", "value": row})
	})
}

func complete(tx *gorm.DB, run *postgres.WorkflowRun, documentID string, result event) error {
	now := time.Now()
	run.Status = "succeeded"
	run.FinishedAt = &now
	return appendEvent(tx, run, event{"type": "RUN_FINISHED", "runId": run.ID, "threadId": documentID, "result": result})
}

func (s *Service) fail(ctx context.Context, id, message string) error {
	return s.change(ctx, id, func(tx *gorm.DB, run *postgres.WorkflowRun) error {
		now := time.Now()
		run.Status = "failed"
		run.ErrorMessage = message
		run.FinishedAt = &now
		return appendEvent(tx, run, event{"type": "RUN_ERROR", "message": message, "code": run.Status, "runId": id})
	})
}
