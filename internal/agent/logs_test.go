package agent

import (
	"fmt"
	"strings"
	"testing"

	openai "github.com/cloudwego/eino-ext/components/model/openai"
)

func TestProviderAuthenticationFailure(t *testing.T) {
	err := fmt.Errorf("adapter: %w", &openai.APIError{HTTPStatusCode: 401, Message: "raw provider body"})
	got := classify(err)
	if got.code != "401" || got.retry || strings.Contains(got.reason, "raw provider body") {
		t.Fatalf("unexpected failure classification: %+v", got)
	}
}
