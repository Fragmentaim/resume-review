package pagequeue

import "sync"

type listeners struct {
	mu            sync.Mutex
	subscriptions map[string]map[chan struct{}]struct{}
}

func newListeners() listeners {
	return listeners{subscriptions: make(map[string]map[chan struct{}]struct{})}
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

func (s *Service) Subscribe(id string) (<-chan struct{}, func()) { return s.events.subscribe(id) }
