package agent

import (
	"context"
	"encoding/json"
	"errors"
	"maps"
	"regexp"
	"strings"
	"time"

	"github.com/Fragmentaim/resume-review/internal/telemetry"
	"github.com/Fragmentaim/resume-review/internal/workflow"
	"github.com/cloudwego/eino/schema"
	"go.opentelemetry.io/otel/attribute"
	"go.opentelemetry.io/otel/trace"
)

// MiniMax can include <think> sections in Content even when the SDK also
// exposes a separate reasoning field. Only ordinary assistant prose is public.
var thinking = regexp.MustCompile(`(?is)<think>.*?(</think>|$)`)
var sourceCode = regexp.MustCompile("(?i)<[a-z!/][^>]*>|\x60\x60\x60|data:image/")

func visibleText(raw string) string {
	text := strings.TrimSpace(thinking.ReplaceAllString(raw, ""))
	if sourceCode.MatchString(text) {
		return ""
	}
	return text
}

func executeTool(ctx context.Context, input workflow.Input, role string, tool agentTool, call schema.ToolCall) (*schema.Message, *schema.Message, bool, error) {
	started := time.Now()
	activity := workflow.Activity{Agent: role, CallID: call.ID, Kind: "tool_started"}
	var toolCtx context.Context
	var result toolResult
	var err error
	if tool.info == nil {
		err = invalidArgs("工具不可用")
	} else {
		activity.Tool = tool.info.Name
		if err := input.Report(ctx, activity); err != nil {
			return nil, nil, false, err
		}
		label := attribute.String("tool", activity.Tool)
		var span trace.Span
		toolCtx, span = telemetry.Tracer.Start(ctx, "tool."+activity.Tool, trace.WithAttributes(label, attribute.String("agent", role)))
		start := time.Now()
		result, err = tool.call(toolCtx, call.Function.Arguments)
		telemetry.Finish(toolCtx, span, start, "tool", err != nil, label)
	}
	activity.Kind = "tool_finished"
	activity.Arguments = result.Arguments
	activity.DurationMS = time.Since(started).Milliseconds()
	var bad invalidArgs
	if err != nil {
		if errors.As(err, &bad) {
			activity.Error = bad.Error()
			result.Value = map[string]any{"accepted": false, "error": bad.Error()}
		} else {
			activity.Error = "工具执行失败"
		}
	} else {
		activity.Result = maps.Clone(result.Value)
		delete(activity.Result, "content") // read_file returns the file only to the model.
	}
	if toolCtx != nil && telemetry.Recording(toolCtx) {
		telemetry.Record(toolCtx, map[string]any{"input": call.Function.Arguments, "output": result.Value, "callId": call.ID})
	}
	if reportErr := input.Report(ctx, activity); reportErr != nil {
		return nil, nil, false, errors.Join(err, reportErr)
	}
	if err != nil && bad == "" {
		return nil, nil, false, err
	}
	payload, err := json.Marshal(result.Value)
	if err != nil {
		return nil, nil, false, err
	}
	return schema.ToolMessage(string(payload), call.ID), result.Preview, bad != "", nil
}
