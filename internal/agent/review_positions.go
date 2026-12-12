package agent

import (
	"context"
	"errors"
	"strings"

	"github.com/Fragmentaim/resume-review/internal/workflow"
	"github.com/cloudwego/eino/schema"
)

type reviewArgs struct {
	Priority     string        `json:"priority"`
	Problem      string        `json:"problem"`
	DeductPoints *float64      `json:"deductPoints"`
	Suggestion   string        `json:"suggestion,omitempty"`
	BlockIDs     []string      `json:"blockIds,omitempty"`
	PageNo       int           `json:"pageNo,omitempty"`
	BBox         *workflow.Box `json:"bbox,omitempty"`
}

type jobArgs struct {
	Requirement   string   `json:"requirement"`
	Kind          string   `json:"kind"`
	Status        string   `json:"status"`
	Reason        string   `json:"reason"`
	BlockIDs      []string `json:"blockIds,omitempty"`
	ContextQuotes []string `json:"contextQuotes,omitempty"`
}

func (a reviewArgs) finding(role string, input workflow.Input) (workflow.Finding, error) {
	f := workflow.Finding{Problem: a.Problem, Priority: a.Priority, DeductPoints: a.DeductPoints, Suggestion: a.Suggestion, PageNo: a.PageNo, BBox: a.BBox}
	blocks, err := resolveBlocks(input, a.BlockIDs, 0)
	if err != nil {
		return f, err
	}
	for _, block := range blocks {
		f.Locations = append(f.Locations, block.Location)
	}
	if role == workflow.Layout && f.Suggestion != "" {
		return f, errors.New("排版工具只提交问题和位置")
	}
	return f, f.Validate(role, len(input.Version.Pages))
}

func (a jobArgs) finding(input workflow.Input) (workflow.Finding, error) {
	f := workflow.Finding{Requirement: a.Requirement, Kind: a.Kind, Status: a.Status, Reason: a.Reason}
	blocks, err := resolveBlocks(input, a.BlockIDs, len(a.ContextQuotes))
	if err != nil {
		return f, err
	}
	for _, block := range blocks {
		f.Evidence = append(f.Evidence, workflow.Evidence{Source: "resume", Text: block.Text, Location: &block.Location})
	}
	for _, quote := range a.ContextQuotes {
		quote = strings.TrimSpace(quote)
		if quote == "" || !strings.Contains(input.ReviewContext, quote) {
			return f, errors.New("contextQuotes 必须逐字引用用户补充信息")
		}
		f.Evidence = append(f.Evidence, workflow.Evidence{Source: "review_context", Text: quote})
	}
	return f, f.Validate(workflow.Job, len(input.Version.Pages))
}

func resolveBlocks(input workflow.Input, ids []string, quotes int) ([]workflow.Paragraph, error) {
	if len(ids)+quotes > 8 {
		return nil, errors.New("每项最多引用 8 处原文")
	}
	blocks := make([]workflow.Paragraph, 0, len(ids))
	seen := map[string]bool{}
	for _, id := range ids {
		b, ok := input.Paragraphs[id]
		if !ok {
			return nil, errors.New("blockIds 只能引用本次段落索引中的编号")
		}
		if !seen[id] {
			blocks = append(blocks, b)
			seen[id] = true
		}
	}
	return blocks, nil
}

func reviewTool(role string, input workflow.Input, submit func(context.Context, workflow.Finding) error) agentTool {
	seen := make(map[string]bool)
	save := func(ctx context.Context, f workflow.Finding, err error) (toolResult, error) {
		if err != nil {
			return toolResult{}, invalidArgs(err.Error())
		}
		key := f.Problem
		if role == workflow.Job {
			key = f.Requirement
		}
		key = strings.TrimSpace(key)
		if seen[key] {
			return toolResult{Value: map[string]any{"accepted": true, "duplicate": true}}, nil
		}
		if len(seen) >= 30 {
			return toolResult{}, invalidArgs("已达到单项审阅的 30 条上限，请结束")
		}
		if err := submit(ctx, f); err != nil {
			return toolResult{}, err
		}
		seen[key] = true
		return toolResult{Value: map[string]any{"accepted": true}}, nil
	}
	params := map[string]*schema.ParameterInfo{"blockIds": stringsParam()}
	if role == workflow.Job {
		params["requirement"] = param(schema.String, true)
		params["kind"] = choice("gate", "required", "standard", "preferred")
		params["status"] = choice("met", "partial", "unknown", "unmet")
		params["reason"] = param(schema.String, true)
		params["contextQuotes"] = stringsParam()
		return objectTool("add_job_match_result", params, func(ctx context.Context, a jobArgs) (toolResult, error) {
			f, err := a.finding(input)
			return save(ctx, f, err)
		})
	}
	params["priority"] = choice("high", "normal")
	params["problem"] = param(schema.String, true)
	params["deductPoints"] = param(schema.Number, true)
	name := "add_content_finding"
	if role == workflow.Layout {
		name = "add_layout_finding"
		params["pageNo"] = param(schema.Integer, false)
		params["bbox"] = &schema.ParameterInfo{Type: schema.Object, SubParams: map[string]*schema.ParameterInfo{
			"x": param(schema.Number, true), "y": param(schema.Number, true), "width": param(schema.Number, true), "height": param(schema.Number, true),
		}}
	} else {
		params["suggestion"] = param(schema.String, false)
	}
	return objectTool(name, params, func(ctx context.Context, a reviewArgs) (toolResult, error) {
		f, err := a.finding(role, input)
		return save(ctx, f, err)
	})
}
