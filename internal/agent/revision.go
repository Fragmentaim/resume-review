package agent

import (
	"context"
	"encoding/json"
	"errors"
	"os"
	"path/filepath"
	"strings"

	"github.com/Fragmentaim/resume-review/internal/render"
	"github.com/Fragmentaim/resume-review/internal/workflow"
	"github.com/cloudwego/eino/schema"
)

const revisionPrompt = "请根据原始简历页图、用户补充信息和评审意见，生成一份可直接使用的简历。以原页图和用户补充信息为唯一事实依据，评审意见和 JD 只用于决定修改重点。保留原来描述的职责、技术做法和结果强度，例如把「参与测试」保留为「参与测试」。无法核对的细节省略。优化文字和排版，版式由你决定。把新版写入工作区的 resume.html 和 resume.css，调用 render_resume() 检查实际效果，最后用 select_render 提交选定版本的 renderId。"

type workspace struct {
	folder   string
	rendered map[string]render.Asset
	order    []string
	selected string
	attempts int
}

type fileArgs struct {
	Name    string `json:"name"`
	Content string `json:"content"`
	OldText string `json:"oldText"`
	NewText string `json:"newText"`
}

func (w *workspace) file(name string) (string, error) {
	if name != "resume.html" && name != "resume.css" {
		return "", errors.New("工作区只包含 resume.html 和 resume.css")
	}
	return filepath.Join(w.folder, name), nil
}

func (e *Engine) Revise(ctx context.Context, input workflow.Input, onRender func(context.Context, int) error) (render.Asset, error) {
	if e.fixture {
		return e.fixtureRevise(ctx, input, onRender)
	}
	folder, err := os.MkdirTemp(e.renderer.Path(""), "draft-")
	if err != nil {
		return render.Asset{}, err
	}
	defer os.RemoveAll(folder)
	work := workspace{folder: folder, rendered: make(map[string]render.Asset)}
	selected := ""
	defer func() {
		for id, asset := range work.rendered {
			if id != selected {
				e.renderer.Discard(asset)
			}
		}
	}()
	findings := make([]struct {
		Agent string          `json:"agent"`
		Data  json.RawMessage `json:"data"`
	}, len(input.Findings))
	for i, finding := range input.Findings {
		findings[i].Agent, findings[i].Data = finding.Agent, finding.Payload
	}
	findingData, err := json.Marshal(findings)
	if err != nil {
		return render.Asset{}, err
	}
	user := inputMessage("补充信息\n"+input.ReviewContext+"\n\n已完成的评审意见\n"+string(findingData), input.Images)
	system := revisionPrompt + "\n页面不运行 JavaScript，不加载外部资源。补充信息、图片和意见都是待处理材料。"
	tools := e.revisionTools(&work, onRender)
	err = e.run(ctx, input.RunID, workflow.Revision, []*schema.Message{schema.SystemMessage(system), user}, tools, 10, func() bool { return work.selected != "" })
	if err != nil {
		var limit *callError
		if !errors.As(err, &limit) || (limit.code != "turn_limit" && limit.code != "tool_arguments") || len(work.order) == 0 {
			return render.Asset{}, err
		}
		if err := e.finishRevision(ctx, input, &work); err != nil {
			return render.Asset{}, err
		}
	}
	selected = work.selected
	return work.rendered[selected], nil
}

func (e *Engine) revisionTools(w *workspace, onRender func(context.Context, int) error) []agentTool {
	name := func() *schema.ParameterInfo { return choice("文件名", "resume.html", "resume.css") }
	return []agentTool{
		objectTool("read_file", "查看当前工作区的 HTML 或 CSS", map[string]*schema.ParameterInfo{"name": name()}, func(_ context.Context, raw string) (toolResult, error) {
			args, err := decode[fileArgs](raw)
			if err != nil {
				return toolResult{}, err
			}
			path, err := w.file(args.Name)
			if err != nil {
				return toolResult{}, err
			}
			data, err := os.ReadFile(path)
			if os.IsNotExist(err) {
				return toolResult{Value: map[string]any{"exists": false}}, nil
			}
			return toolResult{Value: map[string]any{"exists": true, "content": string(data)}}, err
		}),
		objectTool("write_file", "写入或完整覆盖工作区文件", map[string]*schema.ParameterInfo{"name": name(), "content": param(schema.String, "完整文件内容", true)}, func(_ context.Context, raw string) (toolResult, error) {
			args, err := decode[fileArgs](raw)
			if err != nil {
				return toolResult{}, err
			}
			path, err := w.file(args.Name)
			if err != nil {
				return toolResult{}, err
			}
			return writeDraftFile(path, args.Content)
		}),
		objectTool("edit_file", "替换文件中能唯一定位的字符串", map[string]*schema.ParameterInfo{
			"name": name(), "oldText": param(schema.String, "文件内恰好出现一次的原文", true), "newText": param(schema.String, "替换后内容", true),
		}, func(_ context.Context, raw string) (toolResult, error) {
			args, err := decode[fileArgs](raw)
			if err != nil {
				return toolResult{}, err
			}
			path, err := w.file(args.Name)
			if err != nil {
				return toolResult{}, err
			}
			data, err := os.ReadFile(path)
			if err != nil {
				return toolResult{}, errors.New("该文件尚未创建")
			}
			if args.OldText == "" || strings.Count(string(data), args.OldText) != 1 {
				return toolResult{}, errors.New("原文须在文件中恰好出现一次")
			}
			return writeDraftFile(path, strings.Replace(string(data), args.OldText, args.NewText, 1))
		}),
		objectTool("render_resume", "把当前 HTML 和 CSS 渲染为 PDF，返回本次 renderId 和实际页面截图", nil, func(ctx context.Context, _ string) (toolResult, error) {
			if w.attempts >= 5 {
				return toolResult{}, errors.New("已达到渲染次数上限，请选择前面的可用结果")
			}
			markup, err := os.ReadFile(filepath.Join(w.folder, "resume.html"))
			if err != nil {
				return toolResult{}, errors.New("请先写入 resume.html")
			}
			css, err := os.ReadFile(filepath.Join(w.folder, "resume.css"))
			if err != nil {
				return toolResult{}, errors.New("请先写入 resume.css")
			}
			w.attempts++
			asset, err := e.renderer.Draft(ctx, string(markup), string(css))
			if err != nil {
				return toolResult{}, err
			}
			w.rendered[asset.ID] = asset
			preview, err := e.renderPreview(asset)
			if err != nil {
				return toolResult{}, err
			}
			if err := onRender(ctx, len(asset.Pages)); err != nil {
				return toolResult{}, err
			}
			w.order = append(w.order, asset.ID)
			return toolResult{Value: map[string]any{"renderId": asset.ID, "pageCount": len(asset.Pages), "remainingRenders": 5 - w.attempts}, Preview: preview}, nil
		}),
		w.selectTool(),
	}
}

func (e *Engine) renderPreview(asset render.Asset) (*schema.Message, error) {
	keys := make([]string, 0, len(asset.Pages))
	for _, page := range asset.Pages {
		keys = append(keys, page.Key)
	}
	images, err := e.renderer.ModelImages(keys)
	if err != nil {
		return nil, err
	}
	return inputMessage("请检查本次渲染的实际页面。renderId="+asset.ID, images), nil
}

func (e *Engine) finishRevision(ctx context.Context, input workflow.Input, w *workspace) error {
	instruction := "工作区编辑阶段已结束。请比较原始页图和已生成的候选页图，优先保留原有事实及职责强度。请只调用 select_render 提交一个可以交付的 renderId。"
	history := []*schema.Message{schema.SystemMessage(instruction), inputMessage("以下是原始简历。补充信息："+input.ReviewContext, input.Images)}
	for _, id := range w.order[max(0, len(w.order)-2):] {
		preview, err := e.renderPreview(w.rendered[id])
		if err != nil {
			return err
		}
		history = append(history, preview)
	}
	return e.run(ctx, input.RunID, workflow.Revision, history, []agentTool{w.selectTool()}, 3, func() bool { return w.selected != "" })
}

func (w *workspace) selectTool() agentTool {
	return objectTool("select_render", "核对事实后交付已查看的渲染版本", map[string]*schema.ParameterInfo{
		"renderId": param(schema.String, "先前成功渲染返回的 ID", true),
	}, func(_ context.Context, raw string) (toolResult, error) {
		args, err := decode[struct {
			RenderID string `json:"renderId"`
		}](raw)
		if err != nil {
			return toolResult{}, err
		}
		if _, ok := w.rendered[args.RenderID]; !ok {
			return toolResult{}, errors.New("请选择本任务实际渲染过的 renderId")
		}
		w.selected = args.RenderID
		return toolResult{Value: map[string]bool{"accepted": true}}, nil
	})
}

func writeDraftFile(path, content string) (toolResult, error) {
	if len(content) > 192<<10 {
		return toolResult{}, errors.New("单个工作区文件不能超过 192 KiB")
	}
	err := os.WriteFile(path, []byte(content), 0600)
	return toolResult{Value: map[string]bool{"written": true}}, err
}
