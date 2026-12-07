package render

import (
	"bytes"
	"strings"

	"golang.org/x/net/html"
)

const csp = "default-src 'none'; style-src 'unsafe-inline'; img-src data:; base-uri 'none'; form-action 'none'"

var forbiddenTags = map[string]bool{
	"script": true, "iframe": true, "frame": true, "frameset": true, "object": true, "embed": true,
	"base": true, "meta": true, "link": true, "svg": true, "math": true, "form": true, "input": true, "video": true, "audio": true,
}

func staticHTML(markup, css string) (string, error) {
	tree, err := html.Parse(strings.NewReader(markup))
	if err != nil {
		return "", err
	}
	var head *html.Node
	var strip func(*html.Node)
	strip = func(parent *html.Node) {
		for node := parent.FirstChild; node != nil; {
			next := node.NextSibling
			if node.Type == html.ElementNode {
				if forbiddenTags[node.Data] {
					parent.RemoveChild(node)
					node = next
					continue
				}
				if node.Data == "head" {
					head = node
				}
				attrs := node.Attr[:0]
				for _, attr := range node.Attr {
					if strings.HasPrefix(attr.Key, "on") || attr.Key == "srcdoc" || attr.Key == "ping" || attr.Key == "srcset" {
						continue
					}
					if attr.Key == "href" {
						value := strings.ToLower(strings.TrimSpace(attr.Val))
						if node.Data != "a" || !(strings.HasPrefix(value, "https://") || strings.HasPrefix(value, "mailto:") || strings.HasPrefix(value, "tel:") || strings.HasPrefix(value, "#")) {
							continue
						}
					}
					if attr.Key == "src" && !strings.HasPrefix(strings.ToLower(attr.Val), "data:image/") {
						continue
					}
					attrs = append(attrs, attr)
				}
				node.Attr = attrs
			}
			strip(node)
			node = next
		}
	}
	strip(tree)
	if head == nil {
		return "", ErrDraft
	}
	meta := &html.Node{Type: html.ElementNode, Data: "meta", Attr: []html.Attribute{
		{Key: "http-equiv", Val: "Content-Security-Policy"}, {Key: "content", Val: csp},
	}}
	head.InsertBefore(meta, head.FirstChild)
	style := &html.Node{Type: html.ElementNode, Data: "style"}
	style.AppendChild(&html.Node{Type: html.TextNode, Data: css})
	head.AppendChild(style)
	var safe bytes.Buffer
	if err := html.Render(&safe, tree); err != nil {
		return "", err
	}
	return safe.String(), nil
}
