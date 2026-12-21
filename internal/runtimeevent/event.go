// Package runtimeevent defines the data allowed across the private sandbox bridge.
package runtimeevent

type Event struct {
	PID      int    `json:"pid,omitempty"`
	Kind     string `json:"hook_event_name"`
	Session  string `json:"session_id,omitempty"`
	Tool     string `json:"tool_name,omitempty"`
	Call     string `json:"tool_use_id,omitempty"`
	Reason   string `json:"reason,omitempty"`
	ExitCode *int   `json:"exit_code,omitempty"`
	OOMKills *int   `json:"oom_kill_total,omitempty"`
}
