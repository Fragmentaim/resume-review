package telemetry

import "testing"

func TestAssembleTeamCalls(t *testing.T) {
	rows := []map[string]string{
		{"traceId": "t", "spanId": "m", "spanName": "llm.chat", "attributes": `{"agent":"designer","run.id":"run","llm.tokens.input":"25","llm.ttft":"0.05","model":"demo"}`, "startTime": "1100000000", "duration": "250000000"},
		{"traceId": "t2", "spanId": "n", "spanName": "tool.view_resume", "attributes": `{"agent":"editor","run.id":"other"}`, "startTime": "1200000000", "duration": "50000000", "statusCode": "2"},
		{"spanName": "document.render"},
	}
	calls, err := assemble(rows)
	if err != nil || len(calls) != 2 {
		t.Fatal(calls, err)
	}
	for _, r := range calls {
		e := r.Entries[0]
		if r.Kind == "model" {
			if r.Start != 1100 || r.Duration != 250 || e.Role != "designer" || e.Input != 25 || e.TTFT != 50 {
				t.Fatal(r)
			}
		} else if e.Name != "view_resume" || !r.Failed || e.Role != "editor" {
			t.Fatal(r)
		}
	}
}

func TestRuntimeToolEvent(t *testing.T) {
	runs, err := assemble([]map[string]string{{
		"spanName": "runtime.PostToolUseFailure", "statusCode": "2", "startTime": "1000000", "duration": "100",
		"attributes": `{"run.id":"run","version.id":"v1","session.id":"s1","tool.id":"t1","agent":"designer","tool":"Edit"}`,
	}})
	if err != nil || len(runs) != 1 {
		t.Fatal(runs, err)
	}
	r := runs[0]
	if !r.Failed || r.Kind != "runtime" || r.Version != "v1" || r.Session != "s1" || r.Call != "t1" || r.Tool != "Edit" || r.Entries[0].Name != "PostToolUseFailure" {
		t.Fatal(r)
	}
}
