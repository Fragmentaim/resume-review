package workflow

import (
	"context"
	"encoding/json"
	"errors"
	"math"
	"strings"

	"github.com/Fragmentaim/resume-review/internal/postgres"
	"github.com/Fragmentaim/resume-review/internal/render"
)

const (
	Layout   = "layout"
	Content  = "content"
	Job      = "job"
	Revision = "revision"
)

var (
	ErrConflict = errors.New("该任务 ID 已用于另一项操作")
	ErrSource   = errors.New("请选择已完成评审的简历版本")
)

type Box = render.Box

type Location struct {
	BlockID string `json:"blockId"`
	PageNo  int    `json:"pageNo"`
	BBox    Box    `json:"bbox"`
}

type Finding struct {
	PageNo       int        `json:"pageNo,omitempty"`
	BBox         *Box       `json:"bbox,omitempty"`
	Locations    []Location `json:"locations,omitempty"`
	Priority     string     `json:"priority,omitempty"`
	Problem      string     `json:"problem,omitempty"`
	DeductPoints *float64   `json:"deductPoints,omitempty"`
	Suggestion   string     `json:"suggestion,omitempty"`
	Requirement  string     `json:"requirement,omitempty"`
	Kind         string     `json:"kind,omitempty"`
	Status       string     `json:"status,omitempty"`
	Reason       string     `json:"reason,omitempty"`
	Evidence     []Evidence `json:"evidence,omitempty"`
}

type Evidence struct {
	Source string `json:"source"`
	Text   string `json:"text"`
	PageNo int    `json:"pageNo,omitempty"`
	BBox   *Box   `json:"bbox,omitempty"`
}

type Scores struct {
	Layout   float64  `json:"layout"`
	Content  float64  `json:"content"`
	JobMatch *float64 `json:"jobMatch,omitempty"`
	HasJD    bool     `json:"hasJD"`
}

type Input struct {
	RunID         string
	Version       postgres.ResumeVersion
	ReviewContext string
	Findings      []postgres.ReviewFinding
	Images        []string
	TextBlocks    []render.TextBlock
}

const MaxFindingLocations = 8

type Engine interface {
	Review(ctx context.Context, agent string, input Input, submit func(context.Context, Finding) error) error
	Revise(ctx context.Context, input Input, onRender func(context.Context, int) error) (render.Asset, error)
}

func (f Finding) Validate(agent string, pageCount int) error {
	if agent == Job {
		switch f.Kind {
		case "gate", "required", "standard", "preferred":
		default:
			return errors.New("无效的要求类别")
		}
		switch f.Status {
		case "met", "unknown", "unmet":
		case "partial":
			if f.Kind == "gate" {
				return errors.New("硬门槛不能标记为部分满足")
			}
		default:
			return errors.New("无效的匹配状态")
		}
		if strings.TrimSpace(f.Requirement) == "" || strings.TrimSpace(f.Reason) == "" {
			return errors.New("请填写要求和理由")
		}
		if len(f.Evidence) > 8 {
			return errors.New("每项要求最多引用 8 条证据")
		}
		for _, item := range f.Evidence {
			if strings.TrimSpace(item.Text) == "" || (item.Source != "resume" && item.Source != "review_context") {
				return errors.New("请填写有效的证据和来源")
			}
			if item.Source == "review_context" && (item.PageNo != 0 || item.BBox != nil) {
				return errors.New("补充信息没有简历页码或坐标")
			}
			if item.PageNo < 0 || item.PageNo > pageCount || (item.BBox != nil && !validLocation(item.PageNo, item.BBox, pageCount)) {
				return errors.New("无效的证据位置")
			}
		}
		return nil
	}
	if strings.TrimSpace(f.Problem) == "" || (f.Priority != "high" && f.Priority != "normal") {
		return errors.New("请填写有效的问题和优先级")
	}
	if f.DeductPoints == nil || math.IsNaN(*f.DeductPoints) || *f.DeductPoints < 0 || *f.DeductPoints > 10 {
		return errors.New("扣分必须在 0 到 10 之间")
	}
	if len(f.Locations) > MaxFindingLocations {
		return errors.New("同一条意见最多标注 8 处")
	}
	if len(f.Locations) > 0 {
		for _, location := range f.Locations {
			if !validLocation(location.PageNo, &location.BBox, pageCount) {
				return errors.New("无效的文字标注位置")
			}
		}
		return nil
	}
	if (agent == Layout || f.PageNo != 0 || f.BBox != nil) && !validLocation(f.PageNo, f.BBox, pageCount) {
		return errors.New("请提供有效的页码和 0–1 的标注坐标")
	}
	return nil
}

func validLocation(page int, box *Box, pageCount int) bool {
	return page >= 1 && page <= pageCount && box != nil && box.X >= 0 && box.Y >= 0 &&
		box.Width > 0 && box.Height > 0 && box.X+box.Width <= 1.000001 && box.Y+box.Height <= 1.000001
}

func calculateScores(findings []postgres.ReviewFinding) (Scores, error) {
	score := Scores{Layout: 10, Content: 10}
	var numerator, denominator float64
	weights := map[string]float64{"required": 3, "standard": 2, "preferred": 1}
	values := map[string]float64{"met": 1, "partial": .5}
	for _, item := range findings {
		switch item.Agent {
		case Layout:
			score.Layout -= *item.DeductPoints
		case Content:
			score.Content -= *item.DeductPoints
		case Job:
			var match Finding
			if err := json.Unmarshal(item.Payload, &match); err != nil {
				return score, err
			}
			score.HasJD = true
			weight := weights[match.Kind]
			denominator += weight
			numerator += weight * values[match.Status]
		}
	}
	score.Layout = math.Round(math.Max(0, score.Layout)*100) / 100
	score.Content = math.Round(math.Max(0, score.Content)*100) / 100
	if denominator > 0 {
		percent := math.Round(1000*numerator/denominator) / 10
		score.JobMatch = &percent
	}
	return score, nil
}
