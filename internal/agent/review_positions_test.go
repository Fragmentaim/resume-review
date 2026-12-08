package agent

import (
	"testing"

	"github.com/Fragmentaim/resume-review/internal/render"
	"github.com/Fragmentaim/resume-review/internal/workflow"
)

func TestReviewSubmissionResolvesAnchorsAndLegacyEvidence(t *testing.T) {
	blocks := map[string]render.TextBlock{
		"P1-B01": {ID: "P1-B01", PageNo: 1, Box: render.Box{X: .1, Y: .2, Width: .6, Height: .04}},
		"P2-B01": {ID: "P2-B01", PageNo: 2, Box: render.Box{X: .1, Y: .5, Width: .5, Height: .02}},
	}
	args, err := decode[reviewSubmission](`{"problem":"两处短尾","priority":"normal","deductPoints":0.5,
		"anchors":[{"blockId":"P1-B01"},{"blockId":"P2-B01"},{"blockId":"P2-B01"}],
		"pageNo":2,"bbox":{"x":0.1,"y":0.2,"width":0.9,"height":0.8}}`)
	if err != nil {
		t.Fatal(err)
	}
	finding, err := args.finding(workflow.Layout, blocks)
	if err != nil || len(finding.Locations) != 2 || finding.BBox != nil || finding.PageNo != 0 {
		t.Fatalf("unexpected resolved finding: %+v %v", finding, err)
	}
	if err := finding.Validate(workflow.Layout, 2); err != nil {
		t.Fatal(err)
	}
	evidence, err := decode[reviewSubmission](`{"requirement":"Go","kind":"required","status":"met","reason":"项目证据",
		"evidence":[{"source":"resume","text":"Go","anchor":{"blockId":"P2-B01"}},
			{"source":"resume","text":"Go","pageNo":1}]}`)
	if err != nil {
		t.Fatal(err)
	}
	finding, err = evidence.finding(workflow.Job, blocks)
	if err != nil || len(finding.Evidence) != 2 || finding.Evidence[0].BBox == nil ||
		finding.Evidence[0].PageNo != 2 || finding.Evidence[1].PageNo != 1 {
		t.Fatalf("unexpected resolved evidence: %+v %v", finding.Evidence, err)
	}
	if err := finding.Validate(workflow.Job, 2); err != nil {
		t.Fatal(err)
	}
}
