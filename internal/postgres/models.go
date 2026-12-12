package postgres

import (
	"encoding/json"
	"time"

	"github.com/Fragmentaim/resume-review/internal/ocr"

	pg "gorm.io/driver/postgres"
	"gorm.io/gorm"
	"gorm.io/gorm/logger"
)

type User struct {
	ID        string    `gorm:"type:uuid;primaryKey" json:"id"`
	Email     string    `gorm:"uniqueIndex;not null" json:"email"`
	Role      string    `gorm:"not null" json:"role"`
	Enabled   bool      `gorm:"not null" json:"enabled"`
	CreatedAt time.Time `json:"createdAt"`
}

type EmailLoginCode struct {
	Email     string    `gorm:"primaryKey"`
	Digest    string    `gorm:"not null"`
	SentAt    time.Time `gorm:"not null"`
	ExpiresAt time.Time `gorm:"not null"`
	Attempts  int       `gorm:"not null"`
}

type ResumeDocument struct {
	ID        string    `gorm:"type:uuid;primaryKey" json:"id"`
	OwnerID   string    `gorm:"type:uuid;not null;index" json:"-"`
	Owner     *User     `json:"-"`
	Title     string    `gorm:"not null" json:"title"`
	CreatedAt time.Time `json:"createdAt"`
	UpdatedAt time.Time `gorm:"index" json:"updatedAt"`
}

type ResumeVersion struct {
	ID               string          `gorm:"type:uuid;primaryKey" json:"id"`
	DocumentID       string          `gorm:"type:uuid;not null;uniqueIndex:doc_version" json:"documentId"`
	Document         *ResumeDocument `json:"-"`
	VersionNo        int             `gorm:"not null;uniqueIndex:doc_version" json:"versionNo"`
	ParentVersionID  *string         `gorm:"type:uuid" json:"parentVersionId,omitempty"`
	ParentVersion    *ResumeVersion  `json:"-"`
	Source           string          `gorm:"not null" json:"source"`
	OriginalName     string          `json:"originalName,omitempty"`
	OriginalKey      string          `json:"-"`
	PDFKey           string          `gorm:"not null" json:"-"`
	HTMLKey          string          `json:"-"`
	CSSKey           string          `json:"-"`
	RenderID         string          `json:"-"`
	GeneratedByRunID *string         `gorm:"type:uuid;uniqueIndex" json:"generatedByRunId,omitempty"`
	CreatedAt        time.Time       `json:"createdAt"`
	Pages            []ResumePage    `gorm:"foreignKey:VersionID" json:"pages,omitempty"`
}

type ResumePage struct {
	VersionID string      `gorm:"type:uuid;primaryKey" json:"-"`
	PageNo    int         `gorm:"primaryKey;autoIncrement:false" json:"pageNo"`
	ImageKey  string      `gorm:"not null" json:"-"`
	Width     int         `json:"width"`
	Height    int         `json:"height"`
	OCRStatus string      `gorm:"not null;default:queued;index" json:"ocrStatus"`
	OCRJobID  string      `json:"-"`
	OCRBlocks []ocr.Block `gorm:"type:jsonb;serializer:json" json:"-"`
}

type WorkflowRun struct {
	ID                string          `gorm:"type:uuid;primaryKey" json:"id"`
	VersionID         string          `gorm:"type:uuid;not null;index" json:"versionId"`
	Version           *ResumeVersion  `json:"-"`
	Kind              string          `gorm:"not null" json:"kind"`
	SourceReviewRunID *string         `gorm:"type:uuid;index" json:"sourceReviewRunId,omitempty"`
	SourceReviewRun   *WorkflowRun    `json:"-"`
	ReviewContext     string          `json:"reviewContext,omitempty"`
	Status            string          `gorm:"not null;index:run_queue" json:"status"`
	Scores            json.RawMessage `gorm:"type:jsonb;serializer:json" json:"scores,omitempty"`
	ErrorMessage      string          `json:"errorMessage,omitempty"`
	LastEventSeq      int64           `gorm:"not null" json:"lastEventSeq"`
	ResultVersionID   *string         `gorm:"type:uuid" json:"resultVersionId,omitempty"`
	CreatedAt         time.Time       `gorm:"index:run_queue" json:"createdAt"`
	StartedAt         *time.Time      `json:"startedAt,omitempty"`
	FinishedAt        *time.Time      `json:"finishedAt,omitempty"`
}

type ReviewFinding struct {
	ID           string          `gorm:"type:uuid;primaryKey" json:"id"`
	RunID        string          `gorm:"type:uuid;not null;index" json:"runId"`
	Run          *WorkflowRun    `json:"-"`
	Agent        string          `gorm:"not null" json:"agent"`
	DeductPoints *float64        `json:"deductPoints,omitempty"`
	Payload      json.RawMessage `gorm:"type:jsonb;serializer:json;not null" json:"payload"`
	CreatedAt    time.Time       `json:"createdAt"`
}

type RunEvent struct {
	RunID     string          `gorm:"type:uuid;primaryKey" json:"-"`
	Run       *WorkflowRun    `json:"-"`
	Seq       int64           `gorm:"primaryKey;autoIncrement:false" json:"-"`
	EventType string          `gorm:"not null" json:"-"`
	Payload   json.RawMessage `gorm:"type:jsonb;serializer:json;not null" json:"-"`
	CreatedAt time.Time       `json:"-"`
}

type ModelCall struct {
	ID           string       `gorm:"type:uuid;primaryKey" json:"id"`
	RunID        string       `gorm:"type:uuid;not null;index" json:"runId"`
	Run          *WorkflowRun `json:"-"`
	Agent        string       `gorm:"not null" json:"agent"`
	Provider     string       `gorm:"not null" json:"provider"`
	Model        string       `gorm:"not null" json:"model"`
	Status       string       `gorm:"not null;index" json:"status"`
	StartedAt    time.Time    `gorm:"index" json:"startedAt"`
	LatencyMS    int64        `json:"latencyMs"`
	ErrorCode    string       `json:"errorCode,omitempty"`
	ErrorMessage string       `json:"errorMessage,omitempty"`
}

func Open(dsn string) (*gorm.DB, error) {
	db, err := gorm.Open(pg.Open(dsn), &gorm.Config{TranslateError: true, Logger: logger.Default.LogMode(logger.Silent)})
	if err != nil {
		return nil, err
	}
	pool, err := db.DB()
	if err != nil {
		return nil, err
	}
	pool.SetMaxOpenConns(20)
	pool.SetMaxIdleConns(8)
	pool.SetConnMaxLifetime(30 * time.Minute)
	if err := db.AutoMigrate(&User{}, &EmailLoginCode{}, &ResumeDocument{}, &ResumeVersion{}, &ResumePage{}, &WorkflowRun{}, &ReviewFinding{}, &RunEvent{}, &ModelCall{}); err != nil {
		_ = pool.Close()
		return nil, err
	}
	return db, nil
}
