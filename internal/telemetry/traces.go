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
	Version  string  `json:"version,omitempty"`
	Session  string  `json:"session,omitempty"`
	Call     string  `json:"call,omitempty"`
	Tool     string  `json:"tool,omitempty"`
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
func assemble(logs []map[string]string) ([]Run, error) {
	out := make([]Run, 0, len(logs))
	for _, row := range logs {
		name := row["spanName"]
		kind, operation, _ := strings.Cut(name, ".")
		if name == "llm.chat" {
			kind, operation = "model", name
		} else if kind != "tool" && kind != "runtime" {
			continue
		}
		var attrs map[string]string
		if err := json.Unmarshal([]byte(row["attributes"]), &attrs); err != nil {
			return nil, err
		}
		if attrs["run.id"] == "" {
			continue
		}
		start, duration, err := timing(row)
		if err != nil {
			return nil, err
		}
		run := &Run{Version: attrs["version.id"], Session: attrs["session.id"], Call: attrs["tool.id"], Tool: attrs["tool"], ID: attrs["run.id"], Trace: row["traceId"], Kind: kind, Start: start, Duration: duration, Failed: row["statusCode"] == "2"}

		role := attrs["agent"]
		entry := Entry{ID: row["spanId"], Role: role, Name: operation, Start: start, Duration: duration, Model: attrs["model"], Error: attrs["error.type"]}
		if row["statusCode"] == "2" && entry.Error == "" {
			entry.Error = "执行失败"
		}
		for key, target := range map[string]*int{"llm.tokens.input": &entry.Input, "llm.tokens.output": &entry.Output, "llm.tokens.cached": &entry.Cached} {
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
		run.Entries = []Entry{entry}
		out = append(out, *run)
	}
	sort.Slice(out, func(i, j int) bool { return out[i].Start > out[j].Start })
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
