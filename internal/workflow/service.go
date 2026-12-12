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
	"github.com/google/uuid"
	"gorm.io/gorm"
	"gorm.io/gorm/clause"
)

type Service struct {
	db       *gorm.DB
	resumes  *resume.Service
	renderer *render.Service
	engine   Engine
	parser   PageParser
	events   listeners
	wake     chan struct{}
	workers  sync.WaitGroup
}

type Snapshot struct {
	postgres.WorkflowRun
	Findings []postgres.ReviewFinding `json:"findings"`
}

func New(db *gorm.DB, resumes *resume.Service, renderer *render.Service, engine Engine, parser PageParser) *Service {
	return &Service{
		db: db, resumes: resumes, renderer: renderer, engine: engine, parser: parser,
		events: listeners{subscriptions: make(map[string]map[chan struct{}]struct{})},
		wake:   make(chan struct{}, 1),
	}
}

func (s *Service) Submit(ctx context.Context, run postgres.WorkflowRun, documentID string) error {
	run.ReviewContext = strings.TrimSpace(run.ReviewContext)
	run.Status = "queued"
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
		if err := appendEvent(tx, &run, event{"type": "RUN_STARTED", "runId": run.ID, "threadId": documentID}); err != nil {
			return err
		}
		return tx.Model(&run).Update("last_event_seq", run.LastEventSeq).Error
	})
	if err == nil {
		s.signalWorker()
	}
	return err
}

func sameID(a, b *string) bool {
	if a == nil || b == nil {
		return a == nil && b == nil
	}
	return *a == *b
}

func (s *Service) signalWorker() {
	select {
	case s.wake <- struct{}{}:
	default:
	}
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

func (s *Service) Start(ctx context.Context, workers int) error {
	var interrupted []postgres.WorkflowRun
	if err := s.db.WithContext(ctx).Where("status = ?", "running").Find(&interrupted).Error; err != nil {
		return err
	}
	for _, run := range interrupted {
		if err := s.fail(ctx, run.ID, "interrupted", "服务重启中断了任务，请重新发起"); err != nil {
			return err
		}
	}
	if err := s.db.WithContext(ctx).Model(&postgres.ModelCall{}).Where("status = ?", "running").
		Updates(map[string]any{"status": "failed", "error_code": "interrupted", "error_message": "服务在调用完成前已重启"}).Error; err != nil {
		return err
	}
	// This service owns both queues. Resume previously submitted OCR jobs by ID.
	if err := s.db.WithContext(ctx).Model(&postgres.ResumePage{}).Where("ocr_status = 'running'").Update("ocr_status", "queued").Error; err != nil {
		return err
	}
	for range workers {
		s.workers.Go(func() { s.ocrWorker(ctx) })
		s.workers.Go(func() { s.worker(ctx) })
	}
	return nil
}

func (s *Service) Wait() { s.workers.Wait() }

func (s *Service) worker(ctx context.Context) {
	interval := time.NewTicker(time.Second)
	defer interval.Stop()
	for ctx.Err() == nil {
		run, err := s.claim(ctx)
		if err == nil {
			s.signalWorker()
			s.execute(ctx, run)
			continue
		}
		if !errors.Is(err, gorm.ErrRecordNotFound) && ctx.Err() == nil {
			slog.Error("领取任务失败", "error", err)
		}
		select {
		case <-ctx.Done():
			return
		case <-interval.C:
		case <-s.wake:
		}
	}
}

func (s *Service) claim(ctx context.Context) (postgres.WorkflowRun, error) {
	var run postgres.WorkflowRun
	err := s.db.WithContext(ctx).Transaction(func(tx *gorm.DB) error {
		err := tx.Clauses(clause.Locking{Strength: "UPDATE", Options: "SKIP LOCKED"}).
			Where("status = ?", "queued").
			Where(`NOT EXISTS (SELECT 1 FROM resume_pages
				WHERE version_id = workflow_runs.version_id AND ocr_status IN ('queued', 'running'))`).
			Order("created_at, id").Take(&run).Error
		if err != nil {
			return err
		}
		now := time.Now()
		run.StartedAt = &now
		run.Status = "running"
		return tx.Model(&run).Updates(map[string]any{"status": run.Status, "started_at": now}).Error
	})
	return run, err
}

func (s *Service) execute(parent context.Context, run postgres.WorkflowRun) {
	ctx, cancel := context.WithTimeout(parent, 8*time.Minute)
	defer cancel()
	version, err := s.resumes.WithPages(ctx, run.VersionID)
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
		status, message := "failed", "任务未完成，可以重新运行。"
		if parent.Err() != nil {
			status, message = "interrupted", "服务停止中断了任务，请重新发起。"
		} else if errors.Is(err, context.DeadlineExceeded) {
			message = "任务执行超时，请重试。"
		} else {
			var public interface{ PublicMessage() string }
			if errors.As(err, &public) {
				message = public.PublicMessage()
			}
		}
		if saveErr := s.fail(final, run.ID, status, message); saveErr != nil {
			slog.Error("保存任务失败状态", "runId", run.ID, "error", saveErr)
		}
	}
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
	if run.SourceReviewRunID == nil {
		return ErrSource
	}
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
	err = s.change(ctx, run.ID, func(tx *gorm.DB, stored *postgres.WorkflowRun) error {
		created, err := s.resumes.AppendVersion(tx, input.Version, asset, "ai", &run.ID)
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
	}
	return err
}

func (s *Service) prepare(run postgres.WorkflowRun, version postgres.ResumeVersion) (Input, error) {
	input := Input{RunID: run.ID, Version: version, ReviewContext: run.ReviewContext, Paragraphs: make(map[string]Paragraph)}
	input.Report = func(ctx context.Context, activity Activity) error {
		return s.Emit(ctx, run.ID, event{"type": "CUSTOM", "name": "resume.activity", "value": activity})
	}
	keys := make([]string, 0, len(version.Pages))
	var index strings.Builder
	for _, page := range version.Pages {
		if page.OCRStatus != "succeeded" {
			return Input{}, failedPage(page.PageNo)
		}
		keys = append(keys, page.ImageKey)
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

func (s *Service) fail(ctx context.Context, id, status, message string) error {
	return s.change(ctx, id, func(tx *gorm.DB, run *postgres.WorkflowRun) error {
		now := time.Now()
		run.Status = status
		run.ErrorMessage = message
		run.FinishedAt = &now
		return appendEvent(tx, run, event{"type": "RUN_ERROR", "message": message, "code": status, "runId": id})
	})
}
