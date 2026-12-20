package postgres

import (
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
	ID               string    `gorm:"type:uuid;primaryKey" json:"id"`
	OwnerID          string    `gorm:"type:uuid;not null;index" json:"-"`
	Owner            *User     `json:"-"`
	Title            string    `gorm:"not null" json:"title"`
	CurrentVersionID string    `gorm:"type:uuid" json:"currentVersionId"`
	CreatedAt        time.Time `json:"createdAt"`
	UpdatedAt        time.Time `gorm:"index" json:"updatedAt"`
}

type ResumeVersion struct {
	ID              string          `gorm:"type:uuid;primaryKey" json:"id"`
	DocumentID      string          `gorm:"type:uuid;not null;uniqueIndex:doc_version" json:"documentId"`
	Document        *ResumeDocument `json:"-"`
	VersionNo       int             `gorm:"not null;uniqueIndex:doc_version" json:"versionNo"`
	ParentVersionID *string         `gorm:"type:uuid" json:"parentVersionId,omitempty"`
	ParentVersion   *ResumeVersion  `json:"-"`
	Source          string          `gorm:"not null" json:"source"`
	OriginalName    string          `json:"originalName,omitempty"`
	Name            string          `gorm:"not null;default:''" json:"name"`
	StorageKey      string          `gorm:"not null;uniqueIndex" json:"-"`
	CreatedAt       time.Time       `json:"createdAt"`
	Pages           []ResumePage    `gorm:"foreignKey:VersionID" json:"pages,omitempty"`
}

type ResumePage struct {
	VersionID string      `gorm:"type:uuid;primaryKey" json:"-"`
	PageNo    int         `gorm:"primaryKey;autoIncrement:false" json:"pageNo"`
	Width     int         `json:"width"`
	Height    int         `json:"height"`
	OCRStatus string      `gorm:"not null;default:queued;index" json:"ocrStatus"`
	OCRJobID  string      `json:"-"`
	OCRBlocks []ocr.Block `gorm:"type:jsonb;serializer:json" json:"-"`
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
	if err := db.AutoMigrate(&User{}, &EmailLoginCode{}, &ResumeDocument{}, &ResumeVersion{}, &ResumePage{}); err != nil {
		_ = pool.Close()
		return nil, err
	}
	return db, nil
}
