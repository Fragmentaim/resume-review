package workflow

import (
	"context"
	"encoding/json"
	"errors"
	"math"
	"strings"

	"github.com/Fragmentaim/resume-review/internal/ocr"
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

type Box struct {
	X      float64 `json:"x"`
	Y      float64 `json:"y"`
	Width  float64 `json:"width"`
	Height float64 `json:"height"`
}

type Location struct {
	BlockID string   `json:"blockId"`
	PageNo  int      `json:"pageNo"`
	Quad    ocr.Quad `json:"quad"`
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
	*Location
}

type Scores struct {
	Layout   float64  `json:"layout"`
	Content  float64  `json:"content"`
	JobMatch *float64 `json:"jobMatch,omitempty"`
	HasJD    bool     `json:"hasJD"`
}

type Paragraph struct {
	Location
	Text string
}

type Input struct {
	RunID         string
	Version       postgres.ResumeVersion
	ReviewContext string
	Findings      []postgres.ReviewFinding
	Images        []string
	Index         string
	Paragraphs    map[string]Paragraph
	Preview       func(role, text string)
	Report        func(context.Context, Activity) error
}

type Engine interface {
	Review(ctx context.Context, agent string, input Input, submit func(context.Context, Finding) error) error
	Revise(ctx context.Context, input Input, onRender func(context.Context, int) error) (render.Asset, error)
}

func (f Finding) Validate(agent string, pageCount int) error {
	if len(f.Problem)+len(f.Suggestion)+len(f.Requirement)+len(f.Reason) > 20_000 {
		return errors.New("单条意见太长，请精简")
	}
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
		return nil
	}
	if strings.TrimSpace(f.Problem) == "" || (f.Priority != "high" && f.Priority != "normal") {
		return errors.New("请填写有效的问题和优先级")
	}
	if f.DeductPoints == nil || math.IsNaN(*f.DeductPoints) || *f.DeductPoints < 0 || *f.DeductPoints > 10 {
		return errors.New("扣分必须在 0 到 10 之间")
	}
	if agent != Layout || len(f.Locations) > 0 {
		if f.BBox != nil || f.PageNo != 0 {
			return errors.New("仅纯视觉排版问题可单独填写 pageNo 和 bbox")
		}
		return nil
	}
	if !validLocation(f.PageNo, f.BBox, pageCount) {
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
