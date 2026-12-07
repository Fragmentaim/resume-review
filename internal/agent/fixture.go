package agent

import (
	"context"
	"strings"
	"time"

	"github.com/Fragmentaim/resume-review/internal/render"
	"github.com/Fragmentaim/resume-review/internal/workflow"
)

func (e *Engine) fixtureReview(ctx context.Context, role string, input workflow.Input, submit func(context.Context, workflow.Finding) error) error {
	call, err := e.startCall(ctx, input.RunID, role)
	if err != nil {
		return err
	}
	select {
	case <-ctx.Done():
		e.finishCall(call, classify(ctx.Err()))
		return ctx.Err()
	case <-time.After(300 * time.Millisecond):
	}
	e.finishCall(call, nil)
	if input.Version.Source == "ai" && role != workflow.Job {
		return nil
	}
	points := 1.0
	var finding workflow.Finding
	switch role {
	case workflow.Layout:
		finding = workflow.Finding{PageNo: 1, BBox: &workflow.Box{X: .08, Y: .07, Width: .84, Height: .12}, Priority: "normal", Problem: "示例页的求职意向和联系方式集中在页首一行，第一眼较难定位。", DeductPoints: &points}
	case workflow.Content:
		finding = workflow.Finding{Priority: "high", Problem: "示例项目列出了技术栈，任务背景和验证结果还可以写得更明确。", DeductPoints: &points, Suggestion: "用一句话交代库存台账服务于什么场景，再列出自己的实现和验证。"}
	case workflow.Job:
		if !strings.Contains(input.ReviewContext, "Go") {
			return nil
		}
		finding = workflow.Finding{Requirement: "具备 Go 开发经验", Kind: "required", Status: "met", Reason: "示例项目使用 Go 实现库存台账。", Evidence: []workflow.Evidence{{Source: "resume", Text: "库存台账 · Go / PostgreSQL", PageNo: 1}}}
	}
	return submit(ctx, finding)
}

func (e *Engine) fixtureRevise(ctx context.Context, input workflow.Input, onRender func(context.Context, int) error) (render.Asset, error) {
	call, err := e.startCall(ctx, input.RunID, workflow.Revision)
	if err != nil {
		return render.Asset{}, err
	}
	e.finishCall(call, nil)
	asset, err := e.renderer.Draft(ctx,
		`<!doctype html><html lang="zh-CN"><head><meta charset="UTF-8"><title>林向南 · 后端开发实习</title></head><body><header><h1>林向南</h1><p>后端开发实习 · 深圳</p><p>sample@example.com</p></header><main><h2>教育背景</h2><p><strong>南方示例大学</strong> · 计算机科学与技术 · 2028 年毕业</p><h2>项目经历</h2><h3>库存台账</h3><p>为社团物资出入库建立台账，使用 Go 实现库存记录与查询，使用 PostgreSQL 保存记录。</p><p>用重复提交和并发出库用例验证库存更新。</p><h2>技能</h2><p>Go、PostgreSQL、Git</p></main></body></html>`,
		`@page{size:A4;margin:19mm} body{font:14px/1.65 "Noto Sans CJK SC","Microsoft YaHei",sans-serif;color:#182433} h1{font-size:30px;margin:0} header p{margin:3px 0;color:#456275} h2{margin:23px 0 9px;border-bottom:1px solid #9baaac;font-size:17px;color:#2b5963} h3,p{margin:6px 0}`)
	if err != nil {
		return render.Asset{}, err
	}
	if err := onRender(ctx, len(asset.Pages)); err != nil {
		e.renderer.Discard(asset)
		return render.Asset{}, err
	}
	return asset, nil
}
