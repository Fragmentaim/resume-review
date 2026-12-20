package resume

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log/slog"
	"net/http"
	"slices"
	"strings"

	"github.com/Fragmentaim/resume-review/internal/render"
)

type object = map[string]any
type content []object
type tool struct {
	Name        string `json:"name"`
	Description string `json:"description"`
	Schema      object `json:"inputSchema"`
	roles       []string
}

func schema(properties object, required ...string) object {
	s := object{"type": "object", "properties": properties, "additionalProperties": false}
	if len(required) > 0 {
		s["required"] = required
	}
	return s
}

var (
	all     = []string{"advisor", "editor", "designer", "reviewer"}
	writers = []string{"editor", "designer"}
	editors = []string{"editor", "designer", "reviewer"}
	text    = object{"type": "string", "minLength": 1}
	page    = schema(object{"page_no": object{"type": "integer", "minimum": 1}})
	jobItem = schema(object{"requirement": text, "reason": text, "matched": object{"type": "boolean"}}, "requirement", "reason", "matched")
	tools   = []tool{
		{"view_resume", "获取本次绑定的原始简历页图，省略 page_no 时查看全部页。", page, all},
		{"get_ocr_blocks", "读取原文段落编号、类型、文字和识别状态。", page, all},
		{"list_annotations", "读取本版本的问题和忽略状态。", schema(object{}), all},
		{"add_annotation", "用原文段落编号标注一个具体问题。", schema(object{"block_ids": object{"type": "array", "items": text, "minItems": 1}, "problem": text}, "block_ids", "problem"), writers},
		{"show_job_match", "按岗位要求提交完整匹配卡片。matched 表示简历有充分证据。", schema(object{"job_title": text, "requirements": object{"type": "array", "minItems": 1, "items": jobItem}}, "job_title", "requirements"), []string{"editor"}},
		{"read_draft", "读取候选稿或当前底稿及其 revision。", schema(object{}), editors},
		{"write_draft", "基于最新 revision 提交完整 HTML 或 CSS。编辑师只能修改正文，保持原有标签和样式。", schema(object{"revision": text, "html": text, "css": text}, "revision"), writers},
		{"render_draft", "渲染候选稿，查看实际页图。", schema(object{}), editors},
		{"submit_draft", "将已检查的渲染稿交给用户确认。", schema(object{}), []string{"reviewer"}},
	}
)

func catalog(role string) []tool {
	var result []tool
	for _, t := range tools {
		if slices.Contains(t.roles, role) {
			result = append(result, t)
		}
	}
	return result
}

type request struct {
	ID     json.RawMessage `json:"id"`
	Method string
	Params struct {
		Name      string
		Arguments json.RawMessage
	}
}

func (s *Team) mcp(w http.ResponseWriter, r *http.Request) {
	role := r.PathValue("role")
	allowed := catalog(role)
	if len(allowed) == 0 {
		http.NotFound(w, r)
		return
	}
	var req request
	if err := json.NewDecoder(http.MaxBytesReader(w, r.Body, 2<<20)).Decode(&req); err != nil {
		http.Error(w, "bad request", 400)
		return
	}
	if len(req.ID) == 0 {
		w.WriteHeader(http.StatusAccepted)
		return
	}
	reply := object{"jsonrpc": "2.0", "id": req.ID}
	switch req.Method {
	case "initialize":
		reply["result"] = object{"protocolVersion": "2025-06-18", "serverInfo": object{"name": "resume", "version": "1.0.0"}, "capabilities": object{"tools": object{}}}
	case "ping":
		reply["result"] = object{}
	case "tools/list":
		reply["result"] = object{"tools": allowed}
	case "tools/call":
		name := req.Params.Name
		if !slices.ContainsFunc(allowed, func(t tool) bool { return t.Name == name }) {
			reply["error"] = object{"code": -32602, "message": "该成员没有此工具权限"}
			break
		}
		data, err := s.toolCall(r.Context(), role, name, req.Params.Arguments)
		if err == nil {
			switch name {
			case "write_draft", "submit_draft", "render_draft", "add_annotation", "show_job_match":
				s.notify()
			}
		}
		if err != nil {
			var invalid problem
			if !errors.As(err, &invalid) {
				slog.Error("团队工具失败", "tool", name, "version", s.version.ID, "error", err)
				invalid = "工具执行失败"
			}
			data = content{{"type": "text", "text": string(invalid)}}
		}
		reply["result"] = object{"content": data, "isError": err != nil}
	default:
		reply["error"] = object{"code": -32601, "message": "method not found"}
	}
	w.Header().Set("Content-Type", "application/json")
	if err := json.NewEncoder(w).Encode(reply); err != nil {
		slog.Warn("MCP reply", "error", err)
	}
}

type problem string

func (e problem) Error() string { return string(e) }

func decode(raw json.RawMessage, dst any) error {
	if len(raw) == 0 {
		raw = []byte("{}")
	}
	d := json.NewDecoder(bytes.NewReader(raw))
	d.DisallowUnknownFields()
	if err := d.Decode(dst); err != nil || d.Decode(new(any)) != io.EOF || string(raw) == "null" {
		return problem("请按工具定义提交参数")
	}
	return nil
}

func result(value any, err error) (content, error) {
	if err != nil {
		return nil, err
	}
	b, err := json.Marshal(value)
	return content{{"type": "text", "text": string(b)}}, err
}

func (s *Team) images(dir string, first, last int) (content, error) {
	var out content
	for n := first; n <= last; n++ {
		data, err := s.store.ModelImages([]string{render.PageKey(dir, n)})
		if err != nil {
			return nil, err
		}
		out = append(out, object{"type": "text", "text": fmt.Sprintf("第 %d 页", n)}, object{"type": "image", "mimeType": "image/png", "data": data[0]})
	}
	return out, nil
}

func (s *Team) invoke(ctx context.Context, role, name string, raw json.RawMessage) (content, error) {
	switch name {
	case "get_ocr_blocks", "view_resume":
		var a struct {
			Page *int `json:"page_no"`
		}
		if err := decode(raw, &a); err != nil {
			return nil, err
		}
		pages, err := s.pages(ctx)
		if err != nil {
			return nil, err
		}
		if len(pages) == 0 {
			return nil, problem("该版本还没有可用页图")
		}
		if a.Page != nil {
			if *a.Page < 1 || *a.Page > len(pages) {
				return nil, problem("页码超出范围")
			}
			pages = pages[*a.Page-1 : *a.Page]
		}
		if name == "view_resume" {
			return s.images(s.version.StorageKey, pages[0].PageNo, pages[len(pages)-1].PageNo)
		}
		var output []object
		for _, p := range pages {
			var blocks []object
			for _, b := range p.OCRBlocks {
				blocks = append(blocks, object{"id": b.ID, "label": b.Label, "text": b.Text})
			}
			output = append(output, object{"page_no": p.PageNo, "status": p.OCRStatus, "blocks": blocks})
		}
		return result(output, nil)
	case "add_annotation":
		var a struct {
			IDs     []string `json:"block_ids"`
			Problem string
		}
		if err := decode(raw, &a); err != nil {
			return nil, err
		}
		return result(s.annotate(ctx, role, a.IDs, strings.TrimSpace(a.Problem)))
	case "show_job_match":
		var a struct {
			Title        string `json:"job_title"`
			Requirements []requirement
		}
		if err := decode(raw, &a); err != nil {
			return nil, err
		}
		return result(s.match(ctx, strings.TrimSpace(a.Title), a.Requirements))
	case "write_draft":
		var edit change
		if err := decode(raw, &edit); err != nil {
			return nil, err
		}
		return result(s.write(role, edit))
	default:
		if err := decode(raw, &struct{}{}); err != nil {
			return nil, err
		}
		switch name {
		case "list_annotations":
			return result(s.annotations(ctx))
		case "read_draft":
			return result(s.read())
		case "render_draft":
			return s.render(ctx, role)
		case "submit_draft":
			return result(s.submit())
		}
	}
	return nil, problem("未知操作")
}
