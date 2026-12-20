package telemetry

import (
	"encoding/json"
	"errors"
	"sort"
	"strconv"
	"strings"
	"time"
)

type Run struct {
	ID       string  `json:"id"`
	Kind     string  `json:"kind"`
	Trace    string  `json:"trace"`
	Start    float64 `json:"start"`
	Duration float64 `json:"duration"`
	Failed   bool    `json:"failed"`
	Entries  []Entry `json:"entries"`
}

type Entry struct {
	ID       string  `json:"id"`
	Role     string  `json:"role"`
	Name     string  `json:"name"`
	Start    float64 `json:"start"`
	Duration float64 `json:"duration"`
	Model    string  `json:"model,omitempty"`
	Attempt  int     `json:"attempt,omitempty"`
	TTFT     float64 `json:"ttft,omitempty"`
	Input    int     `json:"input,omitempty"`
	Output   int     `json:"output,omitempty"`
	Cached   int     `json:"cached,omitempty"`
	Error    string  `json:"error,omitempty"`
}

func (a *Archive) Recent() ([]Run, error) {
	now := time.Now()
	result, err := a.client.GetLogs(a.traces, "logstore-tracing", "", now.Add(-7*24*time.Hour).Unix(), now.Unix()+1, `serviceName:"resume-review"`, 1000, 0, true)
	if err != nil {
		return nil, err
	}
	if result.Progress != "Complete" {
		return nil, errors.New("incomplete trace query")
	}
	return assemble(result.Logs)
}

// ARMS stores nanosecond timestamps and string-valued OTel attributes.
// Match by trace and parent span, independent of export order.
func assemble(logs []map[string]string) ([]Run, error) {
	runs := map[string]*Run{}
	agents := map[string]string{}
	for _, row := range logs {
		name, id := row["spanName"], row["traceId"]
		if role, ok := strings.CutPrefix(name, "agent."); ok {
			agents[row["spanId"]] = role
		}
		if name != "workflow.review" && name != "workflow.revise" {
			continue
		}
		var attrs map[string]string
		if err := json.Unmarshal([]byte(row["attributes"]), &attrs); err != nil {
			return nil, err
		}
		start, duration, err := timing(row)
		if err != nil {
			return nil, err
		}
		wait, err := strconv.ParseFloat(attrs["workflow.wait_seconds"], 64)
		if err != nil {
			return nil, err
		}
		runs[id] = &Run{ID: attrs["run.id"], Trace: id, Kind: attrs["kind"], Start: start - wait*1000, Duration: duration + wait*1000, Failed: row["statusCode"] == "2"}
	}
	for _, row := range logs {
		run := runs[row["traceId"]]
		name := row["spanName"]
		if run == nil || (name != "llm.chat" && !strings.HasPrefix(name, "tool.")) {
			continue
		}
		var attrs map[string]string
		if err := json.Unmarshal([]byte(row["attributes"]), &attrs); err != nil {
			return nil, err
		}
		start, duration, err := timing(row)
		if err != nil {
			return nil, err
		}
		role := attrs["agent"]
		if role == "" {
			role = agents[row["parentSpanId"]]
		}
		entry := Entry{ID: row["spanId"], Role: role, Name: strings.TrimPrefix(name, "tool."), Start: start, Duration: duration, Model: attrs["model"], Error: attrs["error.type"]}
		if row["statusCode"] == "2" && entry.Error == "" {
			entry.Error = "执行失败"
		}
		for key, target := range map[string]*int{"attempt": &entry.Attempt, "llm.tokens.input": &entry.Input, "llm.tokens.output": &entry.Output, "llm.tokens.cached": &entry.Cached} {
			if v, ok := attrs[key]; ok {
				*target, err = strconv.Atoi(v)
				if err != nil {
					return nil, err
				}
			}
		}
		if value, ok := attrs["llm.ttft"]; ok {
			seconds, err := strconv.ParseFloat(value, 64)
			if err != nil {
				return nil, err
			}
			entry.TTFT = seconds * 1000
		}
		run.Entries = append(run.Entries, entry)
	}
	out := make([]Run, 0, len(runs))
	for _, r := range runs {
		sort.SliceStable(r.Entries, func(i, j int) bool { return r.Entries[i].Start < r.Entries[j].Start })
		out = append(out, *r)
	}
	return out, nil
}
func timing(row map[string]string) (float64, float64, error) {
	t, err := strconv.ParseInt(row["startTime"], 10, 64)
	if err != nil {
		return 0, 0, err
	}
	d, err := strconv.ParseInt(row["duration"], 10, 64)
	return float64(t) / 1e6, float64(d) / 1e6, err
}
