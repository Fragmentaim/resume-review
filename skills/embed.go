package skills

import (
	"embed"
	"io/fs"
	"strings"
	"text/template"
)

//go:embed */*.md
var files embed.FS

type Prompts struct {
	templates *template.Template
	Tools     map[string]string
}

// Load parses the embedded Markdown once when the server starts. Each source
// is named by its full path so roles can share the filename SKILL.md.
func Load() (*Prompts, error) {
	names, err := fs.Glob(files, "*/*.md")
	if err != nil {
		return nil, err
	}
	p := &Prompts{templates: template.New("skills").Option("missingkey=error"), Tools: map[string]string{}}
	for _, name := range names {
		data, err := files.ReadFile(name)
		if err != nil {
			return nil, err
		}
		if _, err := p.templates.New(name).Parse(string(data)); err != nil {
			return nil, err
		}
	}
	for _, t := range p.templates.Templates() {
		if name, ok := strings.CutPrefix(t.Name(), "tool/"); ok {
			desc, err := p.Render(t.Name(), nil)
			if err != nil {
				return nil, err
			}
			p.Tools[name] = desc
		}
	}
	return p, nil
}

func (p *Prompts) Render(name string, data any) (string, error) {
	var buf strings.Builder
	err := p.templates.ExecuteTemplate(&buf, name, data)
	return strings.TrimSpace(buf.String()), err
}
