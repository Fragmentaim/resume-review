package resume

import (
	"bufio"
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"log/slog"
	"net"
	"net/http"
	"net/http/httputil"
	"os"
	"path/filepath"
	"slices"
	"strings"
	"time"

	"github.com/Fragmentaim/resume-review/internal/postgres"
	"github.com/google/uuid"
)

func (s *Team) listen() error {
	dir := s.dir
	if err := os.MkdirAll(dir, 0700); err != nil {
		return err
	}
	socket := filepath.Join(dir, "team.sock")
	if err := os.Remove(socket); err != nil && !os.IsNotExist(err) {
		return err
	}
	listener, err := net.Listen("unix", socket)
	if err != nil {
		return err
	}
	s.control = http.Client{Timeout: 65 * time.Second, Transport: &http.Transport{DialContext: func(ctx context.Context, _, _ string) (net.Conn, error) {
		return (&net.Dialer{}).DialContext(ctx, "unix", filepath.Join(dir, "control.sock"))
	}}}
	mux := http.NewServeMux()
	mux.HandleFunc("POST /mcp/{role}", s.mcp)
	mux.HandleFunc("POST /runtime/{role}", s.runtimeEvent)
	mux.HandleFunc("GET /draft/{role}", s.draftFile)
	mux.HandleFunc("POST /draft/{role}", s.draftFile)
	mux.HandleFunc("POST /changed", func(w http.ResponseWriter, r *http.Request) { s.notify(); w.WriteHeader(204) })
	proxy := &httputil.ReverseProxy{Rewrite: func(p *httputil.ProxyRequest) {
		p.Out.URL.Path = strings.TrimPrefix(p.In.URL.Path, "/model/"+p.In.PathValue("role"))
		p.Out.URL.RawPath = ""
		p.SetURL(s.config.base)
		p.Out.Header = http.Header{"Content-Type": {"application/json"}, "Anthropic-Version": {"2023-06-01"}, "Authorization": {"Bearer " + s.config.key}}
	}}
	mux.Handle("POST /model/{role}/v1/messages", s.observeModel(proxy))
	mux.Handle("POST /model/{role}/v1/messages/count_tokens", proxy)
	server := http.Server{Handler: mux, ReadHeaderTimeout: 8 * time.Second}
	context.AfterFunc(s.config.lifetime, func() {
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

func (s *Team) wake(ctx context.Context) error {
	s.launch.Lock()
	defer s.launch.Unlock()
	if !s.listening {
		if err := s.listen(); err != nil {
			return err
		}
		s.listening = true
	}
	conn, err := (&net.Dialer{}).DialContext(ctx, "unix", filepath.Join(s.config.root, "launch.sock"))
	if err != nil {
		return err
	}
	defer conn.Close()
	if err = conn.SetDeadline(time.Now().Add(45 * time.Second)); err != nil {
		return err
	}
	if _, err = fmt.Fprintln(conn, s.version.ID); err != nil {
		return err
	}
	reply, err := bufio.NewReader(conn).ReadString('\n')
	if err != nil {
		return err
	}
	if reply != "ready\n" {
		return errors.New("团队沙箱未能启动")
	}
	return nil
}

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

func (s *Team) command(ctx context.Context, action string, payload any) error {
	data, err := json.Marshal(payload)
	if err != nil {
		return err
	}
	req, err := http.NewRequestWithContext(ctx, http.MethodPost, "http://sandbox/"+action, bytes.NewReader(data))
	if err != nil {
		return err
	}
	resp, err := s.control.Do(req)
	if err != nil {
		return err
	}
	defer resp.Body.Close()
	if resp.StatusCode >= 400 {
		return fmt.Errorf("CCCC %s: %s", action, resp.Status)
	}
	return nil
}

type Message struct{ Role, Text, Reply, Option string }

func (s *Team) Send(ctx context.Context, m Message) error {
	text := strings.TrimSpace(m.Text) != "" && m.Option == ""
	choice := m.Option != "" && m.Reply != "" && m.Text == ""
	if !slices.Contains(all, m.Role) || !(text || choice) {
		return problem("请选择成员并输入消息或选择答案")
	}
	if err := s.wake(ctx); err != nil {
		return err
	}
	return s.command(ctx, "send", object{"id": uuid.NewString(), "role": m.Role, "text": m.Text, "reply": m.Reply, "option": m.Option})
}

func (s *Team) Stop(ctx context.Context) error {
	s.launch.Lock()
	defer s.launch.Unlock()
	if !s.listening {
		return nil
	}
	err := s.command(ctx, "stop", object{})
	if errors.Is(err, os.ErrNotExist) {
		return nil
	}
	return err
}

func (s *Team) Snapshot(ctx context.Context) (object, error) {
	history := struct {
		Messages, Activity json.RawMessage
		Working            []string
	}{json.RawMessage("[]"), json.RawMessage("[]"), nil}
	file, err := os.OpenInRoot(s.dir, "history.json")
	if err == nil {
		defer file.Close()
		if err = json.NewDecoder(file).Decode(&history); err != nil {
			return nil, err
		}
	} else if !errors.Is(err, os.ErrNotExist) {
		return nil, err
	}
	pages, err := s.pages(ctx)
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
		"messages": history.Messages, "activity": history.Activity, "working": history.Working,
		"annotations": marks, "jobs": jobs, "locations": locations(pages),
		"revision": d.Revision, "submitted": d.Submitted, "pages": len(d.Preview.Pages), "accepted": d.accepted,
	}, nil
}

func locations(pages []postgres.ResumePage) object {
	locations := object{}
	for _, p := range pages {
		for _, b := range p.OCRBlocks {
			locations[b.ID] = object{"blockId": b.ID, "pageNo": p.PageNo, "quad": b.Quad}
		}
	}
	return locations
}

func (s *Team) draftFile(w http.ResponseWriter, r *http.Request) {
	role := r.PathValue("role")
	var result any
	var err error
	if r.Method == http.MethodPost {
		if !slices.Contains(writers, role) {
			http.Error(w, "没有修改权限", http.StatusForbidden)
			return
		}
		var edit fileEdit
		if err := json.NewDecoder(r.Body).Decode(&edit); err != nil {
			http.Error(w, "无效草稿", http.StatusBadRequest)
			return
		}
		result, err = s.write(role, edit)
		if err == nil {
			s.notify()
		}
	} else {
		if !slices.Contains(all, role) {
			http.NotFound(w, r)
			return
		}
		result, err = s.read()
	}
	if err != nil {
		if IsInvalid(err) {
			http.Error(w, err.Error(), http.StatusConflict)
			return
		}
		slog.Error("草稿同步失败", "error", err)
		http.Error(w, "草稿同步失败", http.StatusInternalServerError)
		return
	}
	w.Header().Set("Content-Type", "application/json")
	if err := json.NewEncoder(w).Encode(result); err != nil {
		slog.Warn("返回草稿", "error", err)
	}
}
