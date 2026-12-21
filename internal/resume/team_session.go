package resume

import (
	"context"
	"errors"
	"net/http"
	"net/url"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"time"

	"github.com/Fragmentaim/resume-review/internal/postgres"
	"github.com/Fragmentaim/resume-review/internal/render"
	"github.com/Fragmentaim/resume-review/internal/telemetry"
	"github.com/google/uuid"
	"gorm.io/gorm"
)

// A session is pinned to an immutable version for the lifetime of its socket.
// Neither a message nor MCP arguments can select another user's version.
type Team struct {
	version      postgres.ResumeVersion
	db           *gorm.DB
	store        *render.Service
	mu           sync.Mutex
	checked      string
	config       *teamRegistry
	dir          string
	control      http.Client
	launch       sync.Mutex
	closeGateway func()
	deleted      bool
	eventMu      sync.Mutex
	changed      chan struct{}
}

type annotation struct {
	ID        string                  `gorm:"type:uuid;primaryKey" json:"id"`
	VersionID string                  `gorm:"type:uuid;not null;index" json:"versionId"`
	Version   *postgres.ResumeVersion `json:"-"`
	AgentID   string                  `gorm:"not null" json:"agentId"`
	BlockIDs  []string                `gorm:"type:jsonb;serializer:json;not null" json:"blockIds"`
	Problem   string                  `gorm:"not null" json:"problem"`
	Ignored   bool                    `gorm:"not null" json:"ignored"`
	CreatedAt time.Time               `json:"createdAt"`
}

type requirement struct {
	Requirement string `json:"requirement"`
	Matched     *bool  `json:"matched"`
	Reason      string `json:"reason"`
}

type jobMatch struct {
	ID           string                  `gorm:"type:uuid;primaryKey" json:"id"`
	VersionID    string                  `gorm:"type:uuid;not null;index" json:"versionId"`
	Version      *postgres.ResumeVersion `json:"-"`
	JobTitle     string                  `gorm:"not null" json:"jobTitle"`
	Requirements []requirement           `gorm:"type:jsonb;serializer:json;not null" json:"requirements"`
	CreatedAt    time.Time               `json:"createdAt"`
}

type teamRegistry struct {
	mu       sync.Mutex
	sessions map[string]*Team
	store    *render.Service
	root     string
	base     *url.URL
	key      string
	archive  *telemetry.Archive
	lifetime context.Context
}

func (svc *Service) ConfigureTeams(ctx context.Context, store *render.Service, archive *telemetry.Archive) error {
	raw := os.Getenv("TEAM_MODEL_URL")
	if raw == "" {
		raw = "https://api.deepseek.com/anthropic"
	}
	base, err := url.Parse(raw)
	key := os.Getenv("MODEL_API_KEY")
	if err != nil || base.Scheme != "https" || base.Host == "" || key == "" {
		return errors.New("需要配置团队模型服务 HTTPS 地址与凭据")
	}
	root := os.Getenv("TEAM_BRIDGE_DIR")
	if root == "" {
		root = "/bridge"
	}
	if err = svc.db.AutoMigrate(&annotation{}, &jobMatch{}); err != nil {
		return err
	}
	svc.teams = teamRegistry{sessions: make(map[string]*Team), store: store, root: root, base: base, key: key, archive: archive, lifetime: ctx}
	return nil
}

// v is already owned by the authenticated user. A version switch never retargets a live agent.
func (svc *Service) TeamFor(v postgres.ResumeVersion) *Team {
	r := &svc.teams
	r.mu.Lock()
	defer r.mu.Unlock()
	if t := r.sessions[v.ID]; t != nil {
		return t
	}
	t := &Team{db: svc.db, version: v, store: r.store, config: r, dir: filepath.Join(r.root, v.ID), changed: make(chan struct{})}
	r.sessions[v.ID] = t
	return t
}

func (s *Team) pages(ctx context.Context) ([]postgres.ResumePage, error) {
	var pages []postgres.ResumePage
	err := s.db.WithContext(ctx).Where("version_id = ?", s.version.ID).Order("page_no").Find(&pages).Error
	return pages, err
}

func (s *Team) annotations(ctx context.Context) ([]annotation, error) {
	var rows []annotation
	err := s.db.WithContext(ctx).Where("version_id = ?", s.version.ID).Order("created_at").Find(&rows).Error
	return rows, err
}

func (s *Team) annotate(ctx context.Context, role string, ids []string, issue string) (object, error) {
	if len(ids) == 0 || issue == "" {
		return nil, problem("问题和引用的段落不能为空")
	}
	pages, err := s.pages(ctx)
	if err != nil {
		return nil, err
	}
	valid := map[string]bool{}
	for _, p := range pages {
		for _, block := range p.OCRBlocks {
			valid[block.ID] = true
		}
	}
	for _, id := range ids {
		if !valid[id] {
			return nil, problem("段落编号无效或重复，请重新读取原文")
		}
		delete(valid, id)
	}
	a := annotation{ID: uuid.NewString(), VersionID: s.version.ID, AgentID: role, BlockIDs: ids, Problem: issue}
	return object{"annotation_id": a.ID}, s.db.WithContext(ctx).Create(&a).Error
}

func (s *Team) match(ctx context.Context, title string, items []requirement) (object, error) {
	if title == "" || len(items) == 0 {
		return nil, problem("请提供岗位名称和要求")
	}
	for _, item := range items {
		if strings.TrimSpace(item.Requirement) == "" || item.Matched == nil || strings.TrimSpace(item.Reason) == "" {
			return nil, problem("每条要求需要给出是否满足及依据")
		}
	}
	m := jobMatch{ID: uuid.NewString(), VersionID: s.version.ID, JobTitle: title, Requirements: items}
	return object{"job_match_id": m.ID}, s.db.WithContext(ctx).Create(&m).Error
}
