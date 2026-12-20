package agent

import (
	"context"
	"errors"
	"fmt"
	"io"
	"net/http"
	"strings"
	"time"

	"github.com/Fragmentaim/resume-review/internal/render"
	"github.com/Fragmentaim/resume-review/internal/telemetry"
	"github.com/Fragmentaim/resume-review/internal/workflow"
	"github.com/Fragmentaim/resume-review/skills"
	"github.com/cloudwego/eino-ext/components/model/openai"
	"github.com/cloudwego/eino/components/model"
	"github.com/cloudwego/eino/schema"
	"go.opentelemetry.io/otel/attribute"
	"go.opentelemetry.io/otel/trace"
)

type Config struct {
	Mode, BaseURL, APIKey, DefaultModel string
	ReasoningEffort                     string
	RoleModels                          map[string]string
}

type Engine struct {
	renderer     *render.Service
	defaultModel string
	names        map[string]string
	models       map[string]model.ToolCallingChatModel
	prompts      *skills.Prompts
	fixture      bool
}

func New(ctx context.Context, renderer *render.Service, cfg Config) (*Engine, error) {
	prompts, err := skills.Load()
	if err != nil {
		return nil, err
	}
	result := &Engine{renderer: renderer, prompts: prompts, fixture: cfg.Mode == "fixture"}
	if result.fixture {
		result.defaultModel = "local-fixture"
		return result, nil
	}
	if cfg.APIKey == "" || cfg.DefaultModel == "" {
		return nil, errors.New("请配置 MODEL_API_KEY 和 MODEL_NAME，或设置 MODEL_MODE=fixture 运行本地演示")
	}
	result.defaultModel = cfg.DefaultModel
	result.names = cfg.RoleModels
	result.models = make(map[string]model.ToolCallingChatModel)
	for _, role := range []string{workflow.Layout, workflow.Content, workflow.Job, workflow.Revision} {
		name := result.modelID(role)
		if _, exists := result.models[name]; exists {
			continue
		}
		maxTokens := 8192
		config := &openai.ChatModelConfig{
			APIKey: cfg.APIKey, BaseURL: cfg.BaseURL, Model: name,
			HTTPClient: &http.Client{Timeout: 115 * time.Second, Transport: requestCapture{}}, MaxTokens: &maxTokens,
			ReasoningEffort: openai.ReasoningEffortLevel(cfg.ReasoningEffort),
		}
		if strings.Contains(strings.ToLower(name), "minimax-m3.1") {
			maxTokens = 16384
			if config.ReasoningEffort == "" {
				config.ReasoningEffort = openai.ReasoningEffortLevelLow
			}
		}
		client, err := openai.NewChatModel(ctx, config)
		if err != nil {
			return nil, fmt.Errorf("初始化模型 %s: %w", name, err)
		}
		result.models[name] = client
	}
	return result, nil
}

func (e *Engine) modelID(role string) string {
	if name := e.names[role]; name != "" {
		return name
	}
	return e.defaultModel
}

func (e *Engine) Review(ctx context.Context, role string, input workflow.Input, submit func(context.Context, workflow.Finding) error) (err error) {
	labels := []attribute.KeyValue{attribute.String("agent", role)}
	ctx, span := telemetry.Tracer.Start(ctx, "agent."+role, trace.WithAttributes(labels...))
	start := time.Now()
	defer func() { telemetry.Finish(ctx, span, start, "agent", err != nil, labels...) }()
	tool := reviewTool(role, input, submit)
	if e.fixture {
		return e.fixtureReview(ctx, role, input, tool)
	}
	history, err := e.messages(role+"/SKILL.md", input, "")
	if err != nil {
		return err
	}
	return e.run(ctx, input, role, history, []agentTool{tool}, 8, nil)
}

func (e *Engine) messages(system string, input workflow.Input, findings string) ([]*schema.Message, error) {
	instruction, err := e.prompts.Render(system, nil)
	if err != nil {
		return nil, err
	}
	text, err := e.prompts.Render("shared/input.md", struct{ ReviewContext, Index, Findings string }{input.ReviewContext, input.Index, findings})
	if err != nil {
		return nil, err
	}
	return []*schema.Message{schema.SystemMessage(instruction), inputMessage(text, input.Images)}, nil
}

func inputMessage(text string, images []string) *schema.Message {
	parts := []schema.MessageInputPart{{Type: schema.ChatMessagePartTypeText, Text: text}}
	for i := range images {
		parts = append(parts, schema.MessageInputPart{
			Type: schema.ChatMessagePartTypeImageURL,
			Image: &schema.MessageInputImage{
				MessagePartCommon: schema.MessagePartCommon{Base64Data: &images[i], MIMEType: "image/png"},
			},
		})
	}
	return &schema.Message{Role: schema.User, UserInputMultiContent: parts}
}

func (e *Engine) run(ctx context.Context, input workflow.Input, role string, history []*schema.Message, tools []agentTool, maxTurns int, done func() bool) error {
	byName := make(map[string]agentTool, len(tools))
	specs := make([]*schema.ToolInfo, 0, len(tools))
	for _, tool := range tools {
		tool.info.Desc = e.prompts.Tools[tool.info.Name]
		byName[tool.info.Name] = tool
		specs = append(specs, tool.info)
	}
	bound, err := e.models[e.modelID(role)].WithTools(specs)
	if err != nil {
		return err
	}
	var options []model.Option
	if len(specs) == 1 && specs[0].Name == "select_render" {
		options = append(options, model.WithToolChoice(schema.ToolChoiceForced))
	}
	invalid := false
	for range maxTurns {
		message, err := e.generate(ctx, input, role, bound, history, options...)
		if err != nil {
			return err
		}
		if text := visibleText(message.Content); text != "" {
			if err := input.Report(ctx, workflow.Activity{Kind: "message", Agent: role, Model: e.modelID(role), Text: text}); err != nil {
				return err
			}
		}
		if len(message.ToolCalls) == 0 {
			if invalid {
				return &callError{"tool_arguments", "模型提交的工具参数未通过校验，可以重试。", false}
			}
			if done == nil || done() {
				return nil
			}
			reminder, err := e.prompts.Render("revision/reminder.md", nil)
			if err != nil {
				return err
			}
			history = append(history, message, schema.UserMessage(reminder))
			continue
		}
		history = append(history, message)
		var previews []*schema.Message
		invalid = false
		for _, call := range message.ToolCalls {
			response, preview, failed, err := executeTool(ctx, input, role, byName[call.Function.Name], call)
			if err != nil {
				return err
			}
			invalid = invalid || failed
			history = append(history, response)
			if preview != nil {
				previews = append(previews, preview)
			}
		}
		if done != nil && done() {
			return nil
		}
		history = append(history, previews...)
	}
	return &callError{"turn_limit", "模型未在运行限制内完成任务，可以重试。", false}
}

func (e *Engine) generate(ctx context.Context, input workflow.Input, role string, model model.ToolCallingChatModel, history []*schema.Message, options ...model.Option) (*schema.Message, error) {
	for attempt := 0; attempt < 2; attempt++ {
		start := time.Now()
		name := e.modelID(role)
		labels := []attribute.KeyValue{attribute.String("agent", role), attribute.String("model", name)}
		call, span := telemetry.Tracer.Start(ctx, "llm.chat", trace.WithAttributes(labels...))
		span.SetAttributes(attribute.Int("attempt", attempt+1))
		var request capturedRequest
		if telemetry.Recording(call) {
			call = context.WithValue(call, captureKey{}, &request)
		}

		reader, err := model.Stream(call, history, options...)
		var message *schema.Message
		if err == nil {
			message, err = readReply(reader, func(text string) { input.Preview(role, text) }, func() {
				telemetry.FirstToken(call, start, labels...)
			})
		}
		if message != nil && message.ResponseMeta != nil && message.ResponseMeta.Usage != nil {
			u := message.ResponseMeta.Usage
			telemetry.Tokens(call, "input", u.PromptTokens, labels...)
			telemetry.Tokens(call, "output", u.CompletionTokens, labels...)
			span.SetAttributes(attribute.Int("llm.tokens.cached", u.PromptTokenDetails.CachedTokens))
		}
		var failure *callError
		switch {
		case err != nil:
			failure = classify(err)
		case message != nil && message.ResponseMeta != nil && message.ResponseMeta.FinishReason == "length":
			failure = &callError{"output_limit", "模型在输出上限前未完成本轮回复，可以重试。", true}
		case message == nil || (message.Content == "" && len(message.ToolCalls) == 0):
			failure = &callError{"empty_response", "模型服务未返回可用结果，可以重试。", true}
		}
		if failure != nil {
			span.SetAttributes(attribute.String("error.type", failure.code))
		}
		if telemetry.Recording(call) {
			telemetry.Record(call, map[string]any{"input": request, "context": input.ReviewContext, "output": publicReply(message)})
		}
		telemetry.Finish(call, span, start, "llm.chat", failure != nil, labels...)
		if failure == nil {
			return message, nil
		}
		if err := input.Report(ctx, workflow.Activity{
			Kind: "model_error", Agent: role, Model: name, Error: failure.reason, DurationMS: time.Since(start).Milliseconds(),
		}); err != nil {
			return nil, err
		}
		if !failure.retry || attempt == 1 || ctx.Err() != nil {
			return nil, failure
		}
		select {
		case <-ctx.Done():
			return nil, ctx.Err()
		case <-time.After(750 * time.Millisecond):
		}
	}
	return nil, errors.New("模型未返回结果")
}

func readReply(reader *schema.StreamReader[*schema.Message], preview func(string), first func()) (*schema.Message, error) {
	defer reader.Close()
	var chunks []*schema.Message
	var raw strings.Builder
	var last string
	var next time.Time
	defer func() {
		if last != "" {
			preview("")
		}
	}()
	for {
		chunk, err := reader.Recv()
		if err == io.EOF {
			break
		}
		if err != nil {
			return nil, err
		}
		if first != nil && (chunk.Content != "" || chunk.ReasoningContent != "" || len(chunk.ToolCalls) > 0) {
			first()
			first = nil
		}
		chunks = append(chunks, chunk)
		if chunk.Content == "" {
			continue
		}
		raw.WriteString(chunk.Content)
		if time.Now().Before(next) {
			continue
		}
		next = time.Now().Add(80 * time.Millisecond)
		text := visibleText(raw.String())
		// Do not show a partial opening tag at a chunk boundary.
		if i := strings.LastIndex(text, "<"); i >= 0 && !strings.Contains(text[i:], ">") {
			text = text[:i]
		}
		if last != text {
			preview(text)
			last = text
		}
	}
	if len(chunks) == 0 {
		return nil, io.EOF
	}
	return schema.ConcatMessages(chunks)
}
