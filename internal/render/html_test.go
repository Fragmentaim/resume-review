package render

import (
	"strings"
	"testing"
)

func TestStaticHTMLPreservesSafeContent(t *testing.T) {
	markup := `<!doctype html><head><meta http-equiv="refresh" content="0; URL=file:///tmp/secret"><link rel="stylesheet" href="https://foreign.example/style.css"></head><body onload="alert(1)"><script>alert(1)</script><h1>李同学</h1><a href="https://example.com">项目链接</a><img src="file:///tmp/resume.png"><a href="javascript:alert(1)">坏链接</a></body>`
	result, err := staticHTML(markup, `h1{font-size:24px}`)
	if err != nil {
		t.Fatal(err)
	}
	for _, desired := range []string{"Content-Security-Policy", "李同学", "https://example.com", "<style>h1{font-size:24px}</style>"} {
		if !strings.Contains(result, desired) {
			t.Fatalf("missing %q", desired)
		}
	}
	for _, forbidden := range []string{"http-equiv=\"refresh\"", "file://", "foreign.example", "<script", "onload", "javascript:"} {
		if strings.Contains(result, forbidden) {
			t.Fatalf("retained %q", forbidden)
		}
	}
}
