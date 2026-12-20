package workflow

import (
	"context"
	"encoding/json"
	"errors"
	"testing"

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
	s := New(db, docs, renderer, nil, parser, nil)
	doc, err := docs.CreateUpload(ctx, owner.ID, "test", render.Asset{ID: uuid.NewString(), OriginalName: "test.pdf", Pages: []render.Page{{No: 1}, {No: 2}}})
	if err != nil {
		t.Fatal(err)
	}
	run := postgres.WorkflowRun{ID: uuid.NewString(), VersionID: doc.LatestVersionID, Kind: "review"}
	if err := s.Submit(ctx, run, doc.ID); err != nil {
		t.Fatal(err)
	}
	var pending [][]byte
	var ready [][]byte
	s.publish = func(ctx context.Context, route string, body []byte) error {
		if route == runs {
			ready = append(ready, body)
		} else {
			pending = append(pending, body)
		}
		return nil
	}
	if err := s.QueuePages(ctx, run.VersionID, []render.Page{{No: 1}, {No: 2}}); err != nil {
		t.Fatal(err)
	}
	if len(ready) != 0 || len(pending) != 2 {
		t.Fatal("run must wait for OCR")
	}
	for range 2 {
		if err := s.handlePage(ctx, pending[0]); err != nil {
			t.Fatal(err)
		}
	}
	if len(ready) != 0 || parser.submits != 1 {
		t.Fatal("duplicate page or early run")
	}
	if err := s.handlePage(ctx, pending[1]); err == nil {
		t.Fatal("expected permanent failure")
	}
	if len(ready) != 1 || string(ready[0]) != run.ID {
		t.Fatal("run not dispatched")
	}
	for range 2 {
		if err := s.handleRun(ctx, ready[0]); err != nil {
			t.Fatal(err)
		}
	}
	snapshot, err := s.Snapshot(ctx, run.ID)
	if err != nil || snapshot.Status != "failed" || snapshot.ErrorMessage != failedPage(2).Error() || snapshot.LastEventSeq != 2 {
		t.Fatalf("run did not fail exactly once: %+v %v", snapshot, err)
	}
	parser.failSecond = false
	parser.transient = true
	if err := s.RetryOCR(ctx, run.VersionID); err != nil {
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
	version, err := docs.WithPages(ctx, run.VersionID)
	if err != nil || version.Pages[1].OCRStatus != "succeeded" || version.Pages[0].OCRBlocks[1].ID != "P1-B02" {
		t.Fatal("missing page results", err)
	}
	s.publish = func(context.Context, string, []byte) error { return errors.New("offline") }
	run.ID = uuid.NewString()
	if err := s.Submit(ctx, run, doc.ID); err == nil {
		t.Fatal("missing publish error")
	}
	snapshot, err = s.Snapshot(ctx, run.ID)
	if err != nil || snapshot.Status != "failed" {
		t.Fatal("publish failure left pending run", err)
	}
}
