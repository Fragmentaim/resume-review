package workflow

import (
	"context"
	"encoding/json"
	"maps"
	"sync"
	"time"

	"github.com/Fragmentaim/resume-review/internal/postgres"
	"gorm.io/gorm"
	"gorm.io/gorm/clause"
)

// Activity is the user-visible part of a model reply or tool invocation.
// The model's private reasoning, page images and draft sources never belong here.
type Activity struct {
	Agent      string         `json:"agent"`
	Kind       string         `json:"kind"`
	Text       string         `json:"text,omitempty"`
	Model      string         `json:"model,omitempty"`
	Tool       string         `json:"tool,omitempty"`
	CallID     string         `json:"callId,omitempty"`
	Arguments  map[string]any `json:"arguments,omitempty"`
	Result     map[string]any `json:"result,omitempty"`
	Error      string         `json:"error,omitempty"`
	DurationMS int64          `json:"durationMs,omitempty"`
}

type event map[string]any

type listeners struct {
	mu            sync.Mutex
	subscriptions map[string]map[chan struct{}]struct{}
}

func newListeners() listeners {
	return listeners{subscriptions: make(map[string]map[chan struct{}]struct{})}
}

// A slow or reconnecting client receives the latest text for each role.
// Only the completed public message is written to run_events.
func (s *Service) setPreview(id, role, text string) {
	s.drafts.mu.Lock()
	if text == "" {
		delete(s.previews[id], role)
		if len(s.previews[id]) == 0 {
			delete(s.previews, id)
		}
	} else {
		if s.previews[id] == nil {
			s.previews[id] = make(map[string]string)
		}
		s.previews[id][role] = text
	}
	s.drafts.mu.Unlock()
	s.drafts.notify(id)
}

func (s *Service) SubscribeText(id string) (<-chan struct{}, func()) { return s.drafts.subscribe(id) }

func (s *Service) Preview(id string) map[string]string {
	s.drafts.mu.Lock()
	defer s.drafts.mu.Unlock()
	return maps.Clone(s.previews[id])
}

func (l *listeners) subscribe(id string) (<-chan struct{}, func()) {
	l.mu.Lock()
	defer l.mu.Unlock()
	channel := make(chan struct{}, 1)
	set := l.subscriptions[id]
	if set == nil {
		set = make(map[chan struct{}]struct{})
		l.subscriptions[id] = set
	}
	set[channel] = struct{}{}
	return channel, func() {
		l.mu.Lock()
		defer l.mu.Unlock()
		delete(set, channel)
		if len(set) == 0 {
			delete(l.subscriptions, id)
		}
	}
}

func (l *listeners) notify(id string) {
	l.mu.Lock()
	defer l.mu.Unlock()
	for ch := range l.subscriptions[id] {
		select {
		case ch <- struct{}{}:
		default:
		}
	}
}

func appendEvent(tx *gorm.DB, run *postgres.WorkflowRun, value event) error {
	value["timestamp"] = time.Now().UnixMilli()
	payload, err := json.Marshal(value)
	if err != nil {
		return err
	}
	run.LastEventSeq++
	return tx.Create(&postgres.RunEvent{RunID: run.ID, Seq: run.LastEventSeq, EventType: value["type"].(string), Payload: payload}).Error
}

func (s *Service) change(ctx context.Context, id string, mutate func(*gorm.DB, *postgres.WorkflowRun) error) error {
	err := s.db.WithContext(ctx).Transaction(func(tx *gorm.DB) error {
		var run postgres.WorkflowRun
		if err := tx.Clauses(clause.Locking{Strength: "UPDATE"}).Where("id = ?", id).Take(&run).Error; err != nil {
			return err
		}
		if err := mutate(tx, &run); err != nil {
			return err
		}
		return tx.Save(&run).Error
	})
	if err == nil {
		s.events.notify(id)
	}
	return err
}

func (s *Service) Emit(ctx context.Context, id string, value event) error {
	return s.change(ctx, id, func(tx *gorm.DB, run *postgres.WorkflowRun) error { return appendEvent(tx, run, value) })
}

func (s *Service) Subscribe(id string) (<-chan struct{}, func()) { return s.events.subscribe(id) }

func (s *Service) Events(ctx context.Context, id string, after int64) ([]postgres.RunEvent, error) {
	var result []postgres.RunEvent
	err := s.db.WithContext(ctx).Where("run_id = ? AND seq > ?", id, after).Order("seq").Limit(100).Find(&result).Error
	return result, err
}
