package telemetry

import "testing"

func TestAssembleOutOfOrder(t *testing.T) {
	rows := []map[string]string{
		{"traceId": "t", "spanId": "m", "spanName": "llm.chat", "parentSpanId": "a", "attributes": `{"llm.tokens.input":"25","llm.ttft":"0.05","model":"demo"}`, "startTime": "1100000000", "duration": "250000000"},
		{"traceId": "t", "spanId": "a", "spanName": "agent.layout"},
		{"traceId": "t", "spanId": "r", "spanName": "workflow.review", "attributes": `{"run.id":"run","kind":"review","workflow.wait_seconds":"0.1"}`, "startTime": "1000000000", "duration": "500000000", "statusCode": "2"},
		{"traceId": "other", "spanName": "tool.read_file"},
	}
	runs, err := assemble(rows)
	if err != nil || len(runs) != 1 {
		t.Fatal(runs, err)
	}
	run := runs[0]
	if run.Start != 900 || run.Duration != 600 || !run.Failed || len(run.Entries) != 1 {
		t.Fatal(run)
	}
	e := run.Entries[0]
	if e.Role != "layout" || e.Input != 25 || e.TTFT != 50 || e.Duration != 250 {
		t.Fatal(e)
	}
}
