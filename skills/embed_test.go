package skills

import (
	"strings"
	"testing"
)

func TestPromptAssembly(t *testing.T) {
	p, err := Load()
	if err != nil {
		t.Fatal(err)
	}
	for _, role := range []string{"layout", "content", "job"} {
		text, err := p.Render(role+"/SKILL.md", nil)
		if err != nil || !strings.Contains(text, "共同评审规则") || !strings.Contains(text, "blockIds") || strings.Contains(text, "anchors") {
			t.Errorf("%s prompt: %v", role, err)
		}
	}
	data := map[string]string{"ReviewContext": "{{.Index}}", "Index": "P1-B01 [text] 示例段落", "Findings": ""}
	text, err := p.Render("shared/input.md", data)
	if err != nil || !strings.Contains(text, "{{.Index}}") || strings.Count(text, "P1-B01") != 1 || strings.Contains(text, "已完成的评审意见") {
		t.Fatalf("%s %v", text, err)
	}
	for _, name := range []string{"add_layout_finding", "add_content_finding", "add_job_match_result", "read_file", "write_file", "edit_file", "render_resume", "select_render"} {
		if p.Tools[name] == "" {
			t.Errorf("missing tool description for %s", name)
		}
	}
}
