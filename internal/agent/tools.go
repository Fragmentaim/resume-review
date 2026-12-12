package agent

import (
	"context"
	"encoding/json"
	"strings"

	"github.com/cloudwego/eino/schema"
)

// Only argument errors are returned to the model for correction. Failures in
// the database, filesystem and event stream interrupt the run.
type invalidArgs string

func (e invalidArgs) Error() string { return string(e) }

type toolResult struct {
	Value     map[string]any
	Arguments map[string]any
	Preview   *schema.Message
}

type agentTool struct {
	info *schema.ToolInfo
	call func(context.Context, string) (toolResult, error)
}

type toolArgs interface {
	summary() map[string]any
}

func objectTool[T toolArgs](name string, params map[string]*schema.ParameterInfo, call func(context.Context, T) (toolResult, error)) agentTool {
	info := &schema.ToolInfo{Name: name, ParamsOneOf: schema.NewParamsOneOfByParams(params)}
	invoke := func(ctx context.Context, raw string) (toolResult, error) {
		var args T
		decoder := json.NewDecoder(strings.NewReader(raw))
		decoder.DisallowUnknownFields()
		if err := decoder.Decode(&args); err != nil || strings.TrimSpace(raw[decoder.InputOffset():]) != "" {
			return toolResult{}, invalidArgs("参数格式不正确，请按当前工具的字段提交一个 JSON 对象")
		}
		result, err := call(ctx, args)
		if err != nil {
			return toolResult{}, err
		}
		// Expose only the fields of an accepted call. Rejected arguments may contain arbitrary text.
		result.Arguments = args.summary()
		return result, nil
	}
	return agentTool{info: info, call: invoke}
}

func (a reviewArgs) summary() map[string]any {
	m := map[string]any{"priority": a.Priority, "deductPoints": a.DeductPoints}
	if len(a.BlockIDs) > 0 {
		m["blockIds"] = a.BlockIDs
	}
	if a.BBox != nil {
		m["pageNo"] = a.PageNo
		m["bbox"] = a.BBox
	}
	return m
}

func (a jobArgs) summary() map[string]any {
	return map[string]any{"kind": a.Kind, "status": a.Status, "blockIds": a.BlockIDs, "contextQuoteCount": len(a.ContextQuotes)}
}

func param(typ schema.DataType, required bool) *schema.ParameterInfo {
	return &schema.ParameterInfo{Type: typ, Required: required}
}

func stringsParam() *schema.ParameterInfo {
	return &schema.ParameterInfo{Type: schema.Array, ElemInfo: param(schema.String, false)}
}

func choice(options ...string) *schema.ParameterInfo {
	return &schema.ParameterInfo{Type: schema.String, Required: true, Enum: options}
}
