package resume

import (
	"context"
	"errors"
	"net/http"
	"strings"
	"sync"
	"time"

	"github.com/Fragmentaim/resume-review/internal/postgres"
	"github.com/Fragmentaim/resume-review/internal/render"
	"github.com/google/uuid"
	"gorm.io/gorm"
)

// A session is pinned to an immutable version for the lifetime of its socket.
// Neither a message nor MCP arguments can select another user's version.
type Team struct {
	version postgres.ResumeVersion
	db      *gorm.DB
	store   *render.Service
	mu      sync.Mutex
	checked string
	control http.Client
	eventMu sync.Mutex
	changed chan struct{}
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

func (svc *Service) StartTeam(ctx context.Context, store *render.Service, versionID, dir, modelBase, key string) error {
	v, err := svc.WithPages(ctx, versionID)
	if err != nil {
		return err
	}
	if len(v.Pages) == 0 {
		return errors.New("简历没有可用页图")
	}
	for _, p := range v.Pages {
		if p.OCRStatus == "processing" || p.OCRStatus == "queued" {
			return errors.New("请在页图解析结束后再绑定沙箱")
		}
	}
	if err := svc.db.AutoMigrate(&annotation{}, &jobMatch{}); err != nil {
		return err
	}
	t := &Team{version: v, db: svc.db, store: store}
	if err := t.start(ctx, dir, modelBase, key); err != nil {
		return err
	}
	svc.Team = t
	return nil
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
	valid := map[string]bool{}
	for _, p := range s.version.Pages {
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
