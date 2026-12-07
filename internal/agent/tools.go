package agent

import (
	"context"
	"encoding/json"

	"github.com/cloudwego/eino/schema"
)

type toolResult struct {
	Value   any
	Preview *schema.Message
}

type agentTool struct {
	info *schema.ToolInfo
	call func(context.Context, string) (toolResult, error)
}

func objectTool(name, desc string, params map[string]*schema.ParameterInfo,
	call func(context.Context, string) (toolResult, error)) agentTool {
	return agentTool{info: &schema.ToolInfo{Name: name, Desc: desc, ParamsOneOf: schema.NewParamsOneOfByParams(params)}, call: call}
}

func param(typ schema.DataType, description string, required bool) *schema.ParameterInfo {
	return &schema.ParameterInfo{Type: typ, Desc: description, Required: required}
}

func choice(description string, options ...string) *schema.ParameterInfo {
	return &schema.ParameterInfo{Type: schema.String, Desc: description, Required: true, Enum: options}
}

func bounds(required bool) *schema.ParameterInfo {
	return &schema.ParameterInfo{Type: schema.Object, Required: required, Desc: "左上角为原点，坐标和范围为整页比例 0–1",
		SubParams: map[string]*schema.ParameterInfo{
			"x":      param(schema.Number, "左边缘比例", true),
			"y":      param(schema.Number, "上边缘比例", true),
			"width":  param(schema.Number, "宽度比例", true),
			"height": param(schema.Number, "高度比例", true),
		},
	}
}

func decode[T any](data string) (T, error) {
	var args T
	err := json.Unmarshal([]byte(data), &args)
	return args, err
}
