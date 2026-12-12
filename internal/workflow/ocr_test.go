package workflow

import (
	"context"
	"errors"
	"testing"

	"github.com/Fragmentaim/resume-review/internal/ocr"
	"github.com/Fragmentaim/resume-review/internal/postgres"
	"github.com/Fragmentaim/resume-review/internal/render"
	"github.com/Fragmentaim/resume-review/internal/resume"
	"github.com/Fragmentaim/resume-review/internal/testdb"
	"github.com/google/uuid"
	"gorm.io/gorm"
)

type recordingParser struct {
	submits    int
	failSecond bool
	waited     []string
}

func (p *recordingParser) Submit(context.Context, string, bool) (string, error) {
	p.submits++
	return uuid.NewString(), nil
}
func (p *recordingParser) Wait(ctx context.Context, id string, no int) (ocr.Result, error) {
	p.waited = append(p.waited, id)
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
	s := New(db, docs, renderer, nil, parser)
	doc, err := docs.CreateUpload(ctx, owner.ID, "test", render.Asset{PDFKey: "test.pdf", Pages: []render.Page{{No: 1, Key: "a.png"}, {No: 2, Key: "b.png"}}})
	if err != nil {
		t.Fatal(err)
	}
	run := postgres.WorkflowRun{ID: uuid.NewString(), VersionID: doc.LatestVersionID, Kind: "review"}
	if err := s.Submit(ctx, run, doc.ID); err != nil {
		t.Fatal(err)
	}
	if _, err := s.claim(ctx); !errors.Is(err, gorm.ErrRecordNotFound) {
		t.Fatalf("review must wait for pages: %v", err)
	}
	first, err := s.claimPage(ctx)
	if err != nil || first.PageNo != 1 || first.Photo {
		t.Fatalf("page 1: %+v, %v", first, err)
	}
	// Another worker can claim page two while the first is still parsing.
	second, err := s.claimPage(ctx)
	if err != nil || second.PageNo != 2 {
		t.Fatalf("page 2: %+v, %v", second, err)
	}
	if _, err := s.claimPage(ctx); !errors.Is(err, gorm.ErrRecordNotFound) {
		t.Fatalf("duplicate claim: %v", err)
	}
	s.processPage(ctx, first)
	s.processPage(ctx, second)
	version, err := docs.WithPages(ctx, run.VersionID)
	if err != nil || version.Pages[0].OCRStatus != "succeeded" || version.Pages[1].OCRStatus != "failed" || version.Pages[0].OCRBlocks[1].ID != "P1-B02" {
		t.Fatalf("page results %+v: %v", version.Pages, err)
	}
	claimed, err := s.claim(ctx)
	if err != nil {
		t.Fatal(err)
	}
	s.execute(ctx, claimed)
	snapshot, err := s.Snapshot(ctx, run.ID)
	if err != nil || snapshot.Status != "failed" || snapshot.ErrorMessage != failedPage(2).Error() {
		t.Fatalf("missing page failure: %+v, %v", snapshot, err)
	}
	parser.failSecond = false
	if err := docs.RetryOCR(ctx, run.VersionID); err != nil {
		t.Fatal(err)
	}
	retry, err := s.claimPage(ctx)
	if err != nil || retry.PageNo != 2 || retry.OCRJobID != "" {
		t.Fatalf("retry: %+v %v", retry, err)
	}
	s.processPage(ctx, retry)
	for range 2 {
		run.ID = uuid.NewString()
		if err := s.Submit(ctx, run, doc.ID); err != nil {
			t.Fatal(err)
		}
		if _, err := s.claim(ctx); err != nil {
			t.Fatal(err)
		}
		if _, err := s.claimPage(ctx); !errors.Is(err, gorm.ErrRecordNotFound) {
			t.Fatalf("repeated OCR: %v", err)
		}
	}
	if parser.submits != 3 {
		t.Fatalf("got %d submits for 2 pages and 1 retry", parser.submits)
	}
	// A restart should resume a persisted provider job rather than resubmit.
	if err := db.Model(&postgres.ResumePage{}).Where("version_id = ? AND page_no = 1", run.VersionID).Update("ocr_status", "running").Error; err != nil {
		t.Fatal(err)
	}
	if err := s.Start(ctx, 0); err != nil {
		t.Fatal(err)
	}
	recovered, err := s.claimPage(ctx)
	if err != nil {
		t.Fatal(err)
	}
	s.processPage(ctx, recovered)
	if parser.submits != 3 || parser.waited[3] != parser.waited[0] {
		t.Fatal("lost the submitted job ID on restart")
	}
}
