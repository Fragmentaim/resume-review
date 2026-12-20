package agent

import (
	"encoding/json"
	"github.com/cloudwego/eino/schema"
	"strings"
	"testing"
)

func TestCapture(t *testing.T) {
	var req capturedRequest
	if err := json.Unmarshal([]byte(`{"messages":[{"role":"user","content":[{"type":"text","text":"Go"},{"type":"image_url","image_url":{"url":"data:image/png;base64,private"}}]},{"role":"assistant","reasoning_content":"private","reasoning_details":["private"],"content":"<think>private</think>OK"}]}`), &req); err != nil {
		t.Fatal(err)
	}
	stripPrivate(req)
	response := publicReply(&schema.Message{Content: "answer<think>private", ReasoningContent: "private"})
	data, err := json.Marshal([]any{req, response})
	if err != nil {
		t.Fatal(err)
	}
	s := string(data)
	if strings.Contains(s, "private") || !strings.Contains(s, "image_index") || !strings.Contains(s, "Go") || !strings.Contains(s, "answer") || !strings.Contains(s, "OK") {
		t.Fatal("unexpected capture", s)
	}
}
