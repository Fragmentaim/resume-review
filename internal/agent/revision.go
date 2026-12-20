package agent

import (
	"context"
	"encoding/json"
	"errors"
	"os"
	"path/filepath"
	"strings"
	"time"

	"github.com/Fragmentaim/resume-review/internal/render"
	"github.com/Fragmentaim/resume-review/internal/telemetry"
	"github.com/Fragmentaim/resume-review/internal/workflow"
	"github.com/cloudwego/eino/schema"
)

type workspace struct {
	folder   string
	rendered map[string]render.Asset
	order    []string
	selected string
	attempts int
}

type fileArgs struct {
	Name string `json:"name"`
}

type writeArgs struct {
	fileArgs
	Content string `json:"content"`
}

type editArgs struct {
	fileArgs
	OldText string `json:"oldText"`
	NewText string `json:"newText"`
}

type selectArgs struct {
	RenderID string `json:"renderId"`
}

type renderArgs struct{}

func (a fileArgs) summary() map[string]any {
	return map[string]any{"name": a.Name}
}

func (a selectArgs) summary() map[string]any { return map[string]any{"renderId": a.RenderID} }
func (renderArgs) summary() map[string]any   { return nil }

func (w *workspace) file(name string) (string, error) {
	if name != "resume.html" && name != "resume.css" {
		return "", invalidArgs("工作区只包含 resume.html 和 resume.css")
	}
	return filepath.Join(w.folder, name), nil
}

func (e *Engine) Revise(ctx context.Context, input workflow.Input, onRender func(context.Context, int) error) (result render.Asset, err error) {
	ctx, span := telemetry.Tracer.Start(ctx, "agent.revision")
	start := time.Now()
	defer func() { telemetry.Finish(ctx, span, start, "agent.revision", err != nil) }()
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
	tools := e.revisionTools(&work, onRender)
	if e.fixture {
		err = e.fixtureRevise(ctx, input, &work, tools)
	} else {
		err = e.editRevision(ctx, input, &work, tools)
	}
	if err != nil {
		return render.Asset{}, err
	}
	selected = work.selected
	return work.rendered[selected], nil
}

func (e *Engine) editRevision(ctx context.Context, input workflow.Input, work *workspace, tools []agentTool) error {
	findings := make([]struct {
		Agent string          `json:"agent"`
		Data  json.RawMessage `json:"data"`
	}, len(input.Findings))
	for i, finding := range input.Findings {
		findings[i].Agent, findings[i].Data = finding.Agent, finding.Payload
	}
	findingData, err := json.Marshal(findings)
	if err != nil {
		return err
	}
	history, err := e.messages("revision/SKILL.md", input, string(findingData))
	if err != nil {
		return err
	}
	err = e.run(ctx, input, workflow.Revision, history, tools, 10, func() bool { return work.selected != "" })
	if err != nil {
		var limit *callError
		if !errors.As(err, &limit) || (limit.code != "turn_limit" && limit.code != "tool_arguments") || len(work.order) == 0 {
			return err
		}
		return e.finishRevision(ctx, input, work)
	}
	return nil
}

func (e *Engine) revisionTools(w *workspace, onRender func(context.Context, int) error) []agentTool {
	name := func() *schema.ParameterInfo { return choice("resume.html", "resume.css") }
	return []agentTool{
		objectTool("read_file", map[string]*schema.ParameterInfo{"name": name()}, w.read),
		objectTool("write_file", map[string]*schema.ParameterInfo{
			"name": name(), "content": param(schema.String, true),
		}, w.write),
		objectTool("edit_file", map[string]*schema.ParameterInfo{
			"name": name(), "oldText": param(schema.String, true), "newText": param(schema.String, true),
		}, w.edit),
		objectTool("render_resume", nil, func(ctx context.Context, _ renderArgs) (toolResult, error) {
			return e.renderDraft(ctx, w, onRender)
		}),
		w.selectTool(),
	}
}

func (w *workspace) read(_ context.Context, args fileArgs) (toolResult, error) {
	path, err := w.file(args.Name)
	if err != nil {
		return toolResult{}, err
	}
	data, err := os.ReadFile(path)
	if os.IsNotExist(err) {
		return toolResult{Value: map[string]any{"exists": false}}, nil
	}
	if err != nil {
		return toolResult{}, err
	}
	return toolResult{Value: map[string]any{"exists": true, "content": string(data)}}, nil
}

func (w *workspace) write(_ context.Context, args writeArgs) (toolResult, error) {
	path, err := w.file(args.Name)
	if err != nil {
		return toolResult{}, err
	}
	return writeDraftFile(path, args.Content)
}

func (w *workspace) edit(_ context.Context, args editArgs) (toolResult, error) {
	path, err := w.file(args.Name)
	if err != nil {
		return toolResult{}, err
	}
	content, err := requiredDraftFile(path)
	if err != nil {
		return toolResult{}, err
	}
	if args.OldText == "" || strings.Count(content, args.OldText) != 1 {
		return toolResult{}, invalidArgs("原文须在文件中恰好出现一次")
	}
	return writeDraftFile(path, strings.Replace(content, args.OldText, args.NewText, 1))
}

func requiredDraftFile(path string) (string, error) {
	data, err := os.ReadFile(path)
	if os.IsNotExist(err) {
		return "", invalidArgs("请先写入 " + filepath.Base(path))
	}
	return string(data), err
}

func (e *Engine) renderDraft(ctx context.Context, w *workspace, onRender func(context.Context, int) error) (toolResult, error) {
	const maxRenders = 5
	if w.attempts >= maxRenders {
		return toolResult{}, invalidArgs("已达到渲染次数上限，请选择前面的可用结果")
	}
	markup, err := requiredDraftFile(filepath.Join(w.folder, "resume.html"))
	if err != nil {
		return toolResult{}, err
	}
	css, err := requiredDraftFile(filepath.Join(w.folder, "resume.css"))
	if err != nil {
		return toolResult{}, err
	}
	w.attempts++
	asset, err := e.renderer.Draft(ctx, markup, css)
	if errors.Is(err, render.ErrDraft) || errors.Is(err, render.ErrPages) {
		return toolResult{}, invalidArgs(err.Error())
	}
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
	return toolResult{Value: map[string]any{"renderId": asset.ID, "pageCount": len(asset.Pages), "remainingRenders": maxRenders - w.attempts}, Preview: preview}, nil
}

func (e *Engine) renderPreview(asset render.Asset) (*schema.Message, error) {
	keys := make([]string, 0, len(asset.Pages))
	for _, page := range asset.Pages {
		keys = append(keys, render.PageKey(asset.ID, page.No))
	}
	images, err := e.renderer.ModelImages(keys)
	if err != nil {
		return nil, err
	}
	text, err := e.prompts.Render("revision/preview.md", asset.ID)
	if err != nil {
		return nil, err
	}
	return inputMessage(text, images), nil
}

func (e *Engine) finishRevision(ctx context.Context, input workflow.Input, w *workspace) error {
	history, err := e.messages("revision/select.md", input, "")
	if err != nil {
		return err
	}
	for _, id := range w.order[max(0, len(w.order)-2):] {
		preview, err := e.renderPreview(w.rendered[id])
		if err != nil {
			return err
		}
		history = append(history, preview)
	}
	return e.run(ctx, input, workflow.Revision, history, []agentTool{w.selectTool()}, 3, func() bool { return w.selected != "" })
}

func (w *workspace) selectTool() agentTool {
	return objectTool("select_render", map[string]*schema.ParameterInfo{
		"renderId": param(schema.String, true),
	}, func(_ context.Context, args selectArgs) (toolResult, error) {
		if _, ok := w.rendered[args.RenderID]; !ok {
			return toolResult{}, invalidArgs("请选择本任务实际渲染过的 renderId")
		}
		w.selected = args.RenderID
		return toolResult{Value: map[string]any{"accepted": true}}, nil
	})
}

func writeDraftFile(path, content string) (toolResult, error) {
	if len(content) > 192<<10 {
		return toolResult{}, invalidArgs("单个工作区文件不能超过 192 KiB")
	}
	err := os.WriteFile(path, []byte(content), 0600)
	return toolResult{Value: map[string]any{"written": true}}, err
}
