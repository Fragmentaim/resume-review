package resume

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log/slog"
	"net"
	"net/http"
	"net/http/httputil"
	"net/url"
	"os"
	"path/filepath"
	"slices"
	"strings"
	"time"

	"github.com/google/uuid"
)

func (s *Team) start(ctx context.Context, dir, modelBase, key string) error {
	base, err := url.Parse(modelBase)
	if err != nil || base.Scheme != "https" || base.Host == "" || key == "" {
		return errors.New("需要配置团队模型服务 HTTPS 地址与凭据")
	}
	dir = filepath.Join(dir, s.version.ID)
	if err = os.MkdirAll(dir, 0700); err != nil {
		return err
	}
	socket := filepath.Join(dir, "team.sock")
	if err = os.Remove(socket); err != nil && !os.IsNotExist(err) {
		return err
	}
	listener, err := net.Listen("unix", socket)
	if err != nil {
		return err
	}
	s.control = http.Client{Timeout: 65 * time.Second, Transport: &http.Transport{DialContext: func(ctx context.Context, _, _ string) (net.Conn, error) {
		return (&net.Dialer{}).DialContext(ctx, "unix", filepath.Join(dir, "control.sock"))
	}}}
	s.changed = make(chan struct{})
	mux := http.NewServeMux()
	mux.HandleFunc("POST /mcp/{role}", s.mcp)
	mux.HandleFunc("POST /changed", func(w http.ResponseWriter, r *http.Request) { s.notify(); w.WriteHeader(204) })
	proxy := &httputil.ReverseProxy{Rewrite: func(p *httputil.ProxyRequest) {
		p.SetURL(base)
		p.Out.Host = base.Host
		p.Out.Header = http.Header{"Content-Type": {"application/json"}, "Anthropic-Version": {"2023-06-01"}, "Authorization": {"Bearer " + key}}
	}}
	mux.Handle("POST /v1/messages", proxy)
	mux.Handle("POST /v1/messages/count_tokens", proxy)
	server := http.Server{Handler: mux, ReadHeaderTimeout: 8 * time.Second}
	context.AfterFunc(ctx, func() {
		if err := server.Close(); err != nil {
			slog.Error("关闭团队网关", "error", err)
		}
	})
	go func() {
		if err := server.Serve(listener); !errors.Is(err, http.ErrServerClosed) {
			slog.Error("团队网关停止", "error", err)
		}
	}()
	return nil
}

func (s *Team) Bound(id string) bool { return s != nil && id == s.version.ID }

func (s *Team) notify() {
	s.eventMu.Lock()
	defer s.eventMu.Unlock()
	close(s.changed)
	s.changed = make(chan struct{})
}

func (s *Team) Changes() <-chan struct{} {
	s.eventMu.Lock()
	defer s.eventMu.Unlock()
	return s.changed
}

func (s *Team) command(ctx context.Context, path string, payload any) (json.RawMessage, error) {
	var body io.Reader
	method := "GET"
	if payload != nil {
		method = "POST"
		data, err := json.Marshal(payload)
		if err != nil {
			return nil, err
		}
		body = bytes.NewReader(data)
	}
	req, err := http.NewRequestWithContext(ctx, method, "http://sandbox/"+path, body)
	if err != nil {
		return nil, err
	}
	resp, err := s.control.Do(req)
	if err != nil {
		return nil, err
	}
	defer resp.Body.Close()
	if resp.StatusCode >= 400 {
		return nil, fmt.Errorf("CCCC %s: %s", path, resp.Status)
	}
	return io.ReadAll(resp.Body)
}

type Message struct{ Role, Text, Reply string }

func (s *Team) Send(ctx context.Context, m Message) error {
	if !slices.Contains(all, m.Role) || strings.TrimSpace(m.Text) == "" {
		return problem("请选择成员并输入消息")
	}
	_, err := s.command(ctx, "send", object{"id": uuid.NewString(), "role": m.Role, "text": m.Text, "reply": m.Reply})
	return err
}

func (s *Team) Stop(ctx context.Context) error {
	_, err := s.command(ctx, "stop", object{})
	return err
}

func (s *Team) Snapshot(ctx context.Context) (object, error) {
	messages, err := s.command(ctx, "messages", nil)
	if err != nil {
		return nil, err
	}
	activity, err := s.command(ctx, "activity", nil)
	if err != nil {
		return nil, err
	}
	marks, err := s.annotations(ctx)
	if err != nil {
		return nil, err
	}
	var jobs []jobMatch
	if err = s.db.WithContext(ctx).Where("version_id = ?", s.version.ID).Order("created_at").Find(&jobs).Error; err != nil {
		return nil, err
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	d, err := s.load()
	if err != nil {
		return nil, err
	}
	return object{
		"messages": messages, "activity": activity,
		"annotations": marks, "jobs": jobs, "locations": s.locations(),
		"revision": d.Revision, "submitted": d.Submitted, "pages": len(d.Preview.Pages), "accepted": d.accepted,
	}, nil
}

func (s *Team) locations() object {
	locations := object{}
	for _, p := range s.version.Pages {
		for _, b := range p.OCRBlocks {
			locations[b.ID] = object{"blockId": b.ID, "pageNo": p.PageNo, "quad": b.Quad}
		}
	}
	return locations
}
