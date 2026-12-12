package agent

import (
	"context"
	"encoding/json"
	"errors"
	"strings"
	"time"

	"github.com/Fragmentaim/resume-review/internal/workflow"
	"github.com/cloudwego/eino/schema"
	"github.com/google/uuid"
)

func (e *Engine) fixtureReview(ctx context.Context, role string, input workflow.Input, tool agentTool) error {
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
	var raw string
	switch role {
	case workflow.Layout:
		raw = `{"blockIds":["P1-B01"],"priority":"normal","problem":"示例页的求职意向和联系方式集中在页首一行，第一眼较难定位。","deductPoints":1}`
	case workflow.Content:
		raw = `{"blockIds":["P1-B02","P1-B03"],"priority":"high","problem":"示例项目列出了技术栈，任务背景和验证结果还可以写得更明确。","deductPoints":1,"suggestion":"用一句话交代库存台账服务于什么场景，再列出自己的实现和验证。"}`
	case workflow.Job:
		if !strings.Contains(input.ReviewContext, "Go") {
			return nil
		}
		raw = `{"requirement":"具备 Go 开发经验","kind":"required","status":"met","reason":"示例项目使用 Go 实现库存台账。","blockIds":["P1-B02"]}`
	}
	_, _, rejected, err := executeTool(ctx, input, role, tool, schema.ToolCall{ID: call.ID, Function: schema.FunctionCall{Name: tool.info.Name, Arguments: raw}})
	if err != nil {
		return err
	}
	if rejected {
		return errors.New("演示评审参数无效")
	}
	return input.Report(ctx, workflow.Activity{Agent: role, Kind: "message", Model: call.Model, Text: "本地演示已提交一条示例意见。"})
}

func (e *Engine) fixtureRevise(ctx context.Context, input workflow.Input, w *workspace, tools []agentTool) error {
	call, err := e.startCall(ctx, input.RunID, workflow.Revision)
	if err != nil {
		return err
	}
	e.finishCall(call, nil)
	byName := make(map[string]agentTool, len(tools))
	for _, tool := range tools {
		byName[tool.info.Name] = tool
	}
	invoke := func(name string, args any) error {
		raw, err := json.Marshal(args)
		if err != nil {
			return err
		}
		_, _, invalid, err := executeTool(ctx, input, workflow.Revision, byName[name], schema.ToolCall{ID: uuid.NewString(), Function: schema.FunctionCall{Name: name, Arguments: string(raw)}})
		if invalid {
			return errors.New("演示改稿参数无效")
		}
		return err
	}
	if err := invoke("write_file", writeArgs{fileArgs{"resume.html"}, `<!doctype html><html lang="zh-CN"><head><meta charset="UTF-8"><title>林向南 · 后端开发实习</title></head><body><header><h1>林向南</h1><p>后端开发实习 · 深圳</p><p>sample@example.com</p></header><main><h2>教育背景</h2><p><strong>南方示例大学</strong> · 计算机科学与技术 · 2028 年毕业</p><h2>项目经历</h2><h3>库存台账</h3><p>为社团物资出入库建立台账，使用 Go 实现库存记录与查询，使用 PostgreSQL 保存记录。</p><p>参与测试，使用重复提交和并发出库用例验证库存更新。</p><h2>技能</h2><p>Go、PostgreSQL、Git</p></main></body></html>`}); err != nil {
		return err
	}
	if err := invoke("write_file", writeArgs{fileArgs{"resume.css"}, `@page{size:A4;margin:19mm} body{font:14px/1.65 "Noto Sans CJK SC","Microsoft YaHei",sans-serif;color:#182433} h1{font-size:30px;margin:0} header p{margin:3px 0;color:#456275} h2{margin:23px 0 9px;border-bottom:1px solid #9baaac;font-size:17px;color:#2b5963} h3,p{margin:6px 0}`}); err != nil {
		return err
	}
	if err := invoke("render_resume", renderArgs{}); err != nil {
		return err
	}
	return invoke("select_render", selectArgs{RenderID: w.order[0]})
}
