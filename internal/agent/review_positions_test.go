package agent

import (
	"context"
	"encoding/json"
	"errors"
	"strings"
	"testing"

	"github.com/Fragmentaim/resume-review/internal/ocr"
	"github.com/Fragmentaim/resume-review/internal/postgres"
	"github.com/Fragmentaim/resume-review/internal/workflow"
	"github.com/cloudwego/eino/schema"
)

func indexedInput() workflow.Input {
	return workflow.Input{
		Version:       postgres.ResumeVersion{Pages: []postgres.ResumePage{{PageNo: 1}, {PageNo: 2}}},
		ReviewContext: "岗位要求使用 Go。我可每周到岗五天。",
		Paragraphs: map[string]workflow.Paragraph{
			"P1-B01": {Location: workflow.Location{BlockID: "P1-B01", PageNo: 1, Quad: ocr.Quad{{.1, .5}, {.6, .45}, {.6, .6}, {.1, .62}}}, Text: "使用 Go 实现库存台账"},
			"P2-B01": {Location: workflow.Location{BlockID: "P2-B01", PageNo: 2, Quad: ocr.Quad{{.1, .2}, {.6, .2}, {.6, .25}, {.1, .25}}}, Text: "项目验证"},
		},
	}
}

func TestParagraphReferences(t *testing.T) {
	points := 1.0
	input := indexedInput()
	args := reviewArgs{Priority: "normal", Problem: "职责重复", DeductPoints: &points, BlockIDs: []string{"P1-B01", "P2-B01", "P1-B01"}}
	f, err := args.finding(workflow.Layout, input)
	if err != nil || len(f.Locations) != 2 || f.Locations[1].PageNo != 2 || f.Locations[0].Quad[1][1] != .45 {
		t.Fatalf("%+v %v", f, err)
	}
	args.PageNo = 1
	args.BBox = &workflow.Box{X: .1, Y: .1, Width: .3, Height: .3}
	if _, err := args.finding(workflow.Layout, input); err == nil {
		t.Fatal("mixed references and visual area accepted")
	}
	args.BlockIDs = nil
	if _, err := args.finding(workflow.Content, input); err == nil {
		t.Fatal("model invented a content box")
	}
	if _, err := args.finding(workflow.Layout, input); err != nil {
		t.Fatal(err)
	}
}

func TestJobEvidence(t *testing.T) {
	input := indexedInput()
	a := jobArgs{Kind: "required", Status: "met", Requirement: "Go", Reason: "有项目", BlockIDs: []string{"P1-B01"}, ContextQuotes: []string{"每周到岗五天"}}
	f, err := a.finding(input)
	if err != nil || len(f.Evidence) != 2 || f.Evidence[0].Text != "使用 Go 实现库存台账" || f.Evidence[0].BlockID != "P1-B01" || f.Evidence[1].Location != nil {
		t.Fatalf("%+v %v", f, err)
	}
	a.ContextQuotes = []string{"没有出现的内容"}
	if _, err := a.finding(input); err == nil {
		t.Fatal("unverified context quote")
	}
	a.ContextQuotes = nil
	a.BlockIDs = []string{"P2-B02"}
	if _, err := a.finding(input); err == nil {
		t.Fatal("unknown ID")
	}
	a.BlockIDs = make([]string, 9)
	if _, err := a.finding(input); err == nil || !strings.Contains(err.Error(), "8") {
		t.Fatal("over 8 items")
	}
}

func TestToolFailures(t *testing.T) {
	in := indexedInput()
	var activities []workflow.Activity
	in.Report = func(_ context.Context, a workflow.Activity) error { activities = append(activities, a); return nil }
	dbFailure := errors.New("database error with private information")
	tool := reviewTool(workflow.Content, in, func(context.Context, workflow.Finding) error { return dbFailure })
	call := schema.ToolCall{ID: "1"}
	call.Function.Arguments = `{"problem":"x","priority":"normal","deductPoints":1,"anchors":[]}`
	_, _, rejected, err := executeTool(t.Context(), in, workflow.Content, tool, call)
	if err != nil || !rejected {
		t.Fatal("unknown fields must be rejected")
	}
	call.Function.Arguments = `{"problem":"x","priority":"normal","deductPoints":1}`
	_, _, _, err = executeTool(t.Context(), in, workflow.Content, tool, call)
	if !errors.Is(err, dbFailure) {
		t.Fatal("storage error did not propagate")
	}
	b, err := json.Marshal(activities)
	if err != nil || strings.Contains(string(b), "private") {
		t.Error("internal error leaked into SSE")
	}
}

func TestPublicReply(t *testing.T) {
	for raw, want := range map[string]string{
		"<think>hidden\nsteps</think>结论": "结论",
		"已检查。<think>private":             "已检查。",
		"<html>私密草稿</html>":              "",
		"已核对简历中的 2 项经历。":                 "已核对简历中的 2 项经历。",
	} {
		if got := visibleText(raw); got != want {
			t.Errorf("got %q, want %q", got, want)
		}
	}
}
