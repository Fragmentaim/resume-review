package agent

import (
	"errors"
	"fmt"
	"strings"

	"github.com/Fragmentaim/resume-review/internal/render"
	"github.com/Fragmentaim/resume-review/internal/workflow"
	"github.com/cloudwego/eino/schema"
)

type textAnchor struct {
	BlockID string `json:"blockId"`
	Quote   string `json:"quote"`
}

type anchoredEvidence struct {
	workflow.Evidence
	Anchor *textAnchor `json:"anchor"`
}

type reviewSubmission struct {
	workflow.Finding
	Anchors  []textAnchor       `json:"anchors"`
	Evidence []anchoredEvidence `json:"evidence"`
}

func anchorParameter() *schema.ParameterInfo {
	return &schema.ParameterInfo{Type: schema.Object, Desc: "索引中的文字位置，选整块时只给 blockId",
		SubParams: map[string]*schema.ParameterInfo{
			"blockId": param(schema.String, "原样复制定位索引中的编号", true),
			"quote":   param(schema.String, "仅需标注块中一小段时，填写该块内唯一的连续原文", false),
		},
	}
}

func reviewTextIndex(blocks []render.TextBlock) (string, map[string]render.TextBlock) {
	const maxIndexBytes = 48_000
	var index strings.Builder
	visible := make(map[string]render.TextBlock, len(blocks))
	for _, block := range blocks {
		line := block.ID + " " + strings.Join(strings.Fields(block.Text), " ") + "\n"
		if index.Len()+len(line) > maxIndexBytes {
			continue
		}
		index.WriteString(line)
		visible[block.ID] = block
	}
	return index.String(), visible
}

func (a textAnchor) resolve(blocks map[string]render.TextBlock) (workflow.Location, error) {
	id := strings.TrimSpace(a.BlockID)
	block, ok := blocks[id]
	if !ok {
		return workflow.Location{}, fmt.Errorf("文字块编号 %q 不在定位索引中，请复制原编号", id)
	}
	bbox, err := block.Locate(a.Quote)
	if err != nil {
		return workflow.Location{}, err
	}
	return workflow.Location{BlockID: id, PageNo: block.PageNo, BBox: bbox}, nil
}

func (s reviewSubmission) finding(role string, blocks map[string]render.TextBlock) (workflow.Finding, error) {
	finding := s.Finding
	// Only coordinates resolved by the server are stored as text locations.
	finding.Locations = nil
	if role == workflow.Job {
		for _, item := range s.Evidence {
			evidence := item.Evidence
			if item.Anchor != nil {
				if evidence.Source != "resume" {
					return finding, errors.New("只能给简历原文附加文字定位")
				}
				location, err := item.Anchor.resolve(blocks)
				if err != nil {
					return finding, err
				}
				evidence.PageNo, evidence.BBox = location.PageNo, &location.BBox
			}
			finding.Evidence = append(finding.Evidence, evidence)
		}
		return finding, nil
	}
	if len(s.Anchors) > workflow.MaxFindingLocations {
		return finding, errors.New("一条意见最多选择 8 个文字位置")
	}
	seen := make(map[workflow.Location]bool)
	for _, item := range s.Anchors {
		location, err := item.resolve(blocks)
		if err != nil {
			return finding, err
		}
		if !seen[location] {
			finding.Locations = append(finding.Locations, location)
			seen[location] = true
		}
	}
	if len(finding.Locations) > 0 {
		finding.PageNo, finding.BBox = 0, nil
	}
	return finding, nil
}
