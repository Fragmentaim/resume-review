package workflow

import (
	"encoding/json"
	"testing"

	"github.com/Fragmentaim/resume-review/internal/postgres"
)

func TestScoreCombinesWeightsAndExcludesGates(t *testing.T) {
	deducted := 12.0
	findings := []postgres.ReviewFinding{{Agent: Layout, DeductPoints: &deducted}}
	for _, pair := range []Finding{
		{Kind: "gate", Status: "unmet"},
		{Kind: "required", Status: "met"},
		{Kind: "standard", Status: "partial"},
		{Kind: "preferred", Status: "unknown"},
	} {
		payload, err := json.Marshal(pair)
		if err != nil {
			t.Fatal(err)
		}
		findings = append(findings, postgres.ReviewFinding{Agent: Job, Payload: payload})
	}
	score, err := calculateScores(findings)
	if err != nil {
		t.Fatal(err)
	}
	if !score.HasJD || score.Layout != 0 || score.Content != 10 || score.JobMatch == nil || *score.JobMatch != 66.7 {
		t.Fatalf("unexpected score: %+v", score)
	}
}

func TestFindingLocations(t *testing.T) {
	points := 0.5
	content := Finding{Problem: "跨页问题", Priority: "normal", DeductPoints: &points}
	if err := content.Validate(Content, 2); err != nil {
		t.Fatal(err)
	}
	if err := content.Validate(Layout, 2); err == nil {
		t.Fatal("layout should require location")
	}
	content.PageNo = 2
	content.BBox = &Box{X: .8, Y: .1, Width: .3, Height: .05}
	if err := content.Validate(Layout, 2); err == nil {
		t.Fatal("box extends past the page")
	}
	content.BBox.Width = .2
	if err := content.Validate(Layout, 2); err != nil {
		t.Fatal(err)
	}
}
