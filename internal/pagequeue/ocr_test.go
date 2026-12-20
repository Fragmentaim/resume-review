package pagequeue

import (
	"context"
	"encoding/json"
	"errors"
	"os"
	"testing"
	"time"

	"github.com/Fragmentaim/resume-review/internal/ocr"
	"github.com/Fragmentaim/resume-review/internal/postgres"
	"github.com/Fragmentaim/resume-review/internal/render"
	"github.com/Fragmentaim/resume-review/internal/resume"
	"github.com/Fragmentaim/resume-review/internal/testdb"
	"github.com/google/uuid"
)

type recordingParser struct {
	submits    int
	failSecond bool
	transient  bool
	waited     []string
}

func (p *recordingParser) Submit(context.Context, string, bool) (string, error) {
	p.submits++
	return uuid.NewString(), nil
}
func (p *recordingParser) Wait(ctx context.Context, id string, no int) (ocr.Result, error) {
	p.waited = append(p.waited, id)
	if p.transient {
		return ocr.Result{}, ocr.ErrTemporary
	}
	if no == 2 && p.failSecond {
		return ocr.Result{}, errors.New("provider failure")
	}
	return (ocr.Fixture{}).Wait(ctx, id, no)
}

func TestOCRQueue(t *testing.T) {
	db := testdb.Open(t)
	ctx := t.Context()
	owner := postgres.User{ID: uuid.NewString(), Email: "owner@example.test", Role: "user", Enabled: true}
	if err := db.Create(&owner).Error; err != nil {
		t.Fatal(err)
	}
	renderer, err := render.New(t.TempDir(), "")
	if err != nil {
		t.Fatal(err)
	}
	docs := resume.New(db)
	parser := &recordingParser{failSecond: true}
	s := New(db, renderer, parser)
	doc, err := docs.CreateUpload(ctx, owner.ID, "test", render.Asset{ID: uuid.NewString(), OriginalName: "test.pdf", Pages: []render.Page{{No: 1}, {No: 2}}})
	if err != nil {
		t.Fatal(err)
	}
	var pending [][]byte
	s.publish = func(ctx context.Context, route string, body []byte) error {
		pending = append(pending, body)
		return nil
	}
	if err := s.QueuePages(ctx, doc.CurrentVersionID, 2); err != nil {
		t.Fatal(err)
	}
	if len(pending) != 2 {
		t.Fatal("expected two pages")
	}
	for range 2 {
		if err := s.handlePage(ctx, pending[0]); err != nil {
			t.Fatal(err)
		}
	}
	if parser.submits != 1 {
		t.Fatal("duplicate page or early run")
	}
	if err := s.handlePage(ctx, pending[1]); err == nil {
		t.Fatal("expected permanent failure")
	}
	parser.failSecond = false
	parser.transient = true
	if err := s.RetryOCR(ctx, doc.CurrentVersionID); err != nil {
		t.Fatal(err)
	}
	if len(pending) != 3 {
		t.Fatal("only failed pages should retry")
	}
	if err := s.handlePage(ctx, pending[2]); err != nil {
		t.Fatal(err)
	}
	var retry pageJob
	if len(pending) != 4 || json.Unmarshal(pending[3], &retry) != nil || retry.Attempt != 1 || retry.PageNo != 2 {
		t.Fatal("expected delayed retry")
	}
	parser.transient = false
	// Simulate a process exiting after claim but before completing the provider job.
	if err := db.Model(&postgres.ResumePage{}).Where("version_id=? AND page_no=?", retry.VersionID, retry.PageNo).Update("ocr_status", "processing").Error; err != nil {
		t.Fatal(err)
	}
	if err := s.recoverTasks(ctx); err != nil {
		t.Fatal(err)
	}
	if err := s.handlePage(ctx, pending[3]); err != nil {
		t.Fatal(err)
	}
	if parser.submits != 3 || parser.waited[3] != parser.waited[2] {
		t.Fatal("lost the submitted job ID on restart")
	}
	var rows []postgres.ResumePage
	err = db.Where("version_id = ?", doc.CurrentVersionID).Order("page_no").Find(&rows).Error
	if err != nil || len(rows) != 2 || rows[1].OCRStatus != "succeeded" || rows[0].OCRBlocks[1].ID != "P1-B02" {
		t.Fatal("missing page results", err)
	}
	s.publish = func(context.Context, string, []byte) error { return errors.New("offline") }
	if err := s.QueuePages(ctx, doc.CurrentVersionID, 1); err == nil {
		t.Fatal("missing publish error")
	}
}

func TestRabbitMQPageDelivery(t *testing.T) {
	url := os.Getenv("TEST_AMQP_URL")
	if url == "" {
		t.Skip("requires a dedicated RabbitMQ instance")
	}
	db := testdb.Open(t)
	store, err := render.New(t.TempDir(), "")
	if err != nil {
		t.Fatal(err)
	}
	ctx, stop := context.WithTimeout(t.Context(), 15*time.Second)
	defer stop()
	q := New(db, store, ocr.Fixture{})
	if err := q.Start(ctx, 1, url, stop); err != nil {
		t.Fatal(err)
	}
	defer func() { stop(); q.Wait() }()
	user := postgres.User{ID: uuid.NewString(), Email: "ocr@example.test", Role: "user", Enabled: true}
	if err := db.Create(&user).Error; err != nil {
		t.Fatal(err)
	}
	doc, err := resume.New(db).CreateUpload(ctx, user.ID, "PDF", render.Asset{ID: uuid.NewString(), OriginalName: "test.pdf", Pages: []render.Page{{No: 1}}})
	if err != nil {
		t.Fatal(err)
	}
	change, unsubscribe := q.Subscribe(doc.CurrentVersionID)
	defer unsubscribe()
	if err := q.QueuePages(ctx, doc.CurrentVersionID, 1); err != nil {
		t.Fatal(err)
	}
	select {
	case <-ctx.Done():
		t.Fatal("page delivery failed", ctx.Err())
	case <-change:
	}
	var page postgres.ResumePage
	if err := db.First(&page, "version_id = ?", doc.CurrentVersionID).Error; err != nil {
		t.Fatal(err)
	}
	if page.OCRStatus != "succeeded" || len(page.OCRBlocks) == 0 {
		t.Fatal("missing OCR result")
	}
}
