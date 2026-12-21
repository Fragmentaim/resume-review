package resume

import (
	"context"
	"path/filepath"
	"strings"
	"unicode/utf8"

	"github.com/Fragmentaim/resume-review/internal/postgres"
	"github.com/Fragmentaim/resume-review/internal/render"
	"github.com/google/uuid"
	"gorm.io/gorm"
	"gorm.io/gorm/clause"
)

type Service struct {
	db    *gorm.DB
	teams teamRegistry
}

func New(db *gorm.DB) *Service { return &Service{db: db} }

type Summary struct {
	postgres.ResumeDocument
	VersionCount int64 `json:"versionCount"`
}

type Detail struct {
	postgres.ResumeDocument
	Versions []postgres.ResumeVersion `json:"versions"`
}

func (s *Service) List(ctx context.Context, owner string) ([]Summary, error) {
	docs := []Summary{}
	err := s.db.WithContext(ctx).Table("resume_documents AS d").
		Select("d.*, count(v.id) AS version_count").
		Joins("LEFT JOIN resume_versions v ON v.document_id = d.id").
		Where("d.owner_id = ?", owner).Group("d.id").Order("d.updated_at DESC,d.id DESC").Scan(&docs).Error
	return docs, err
}

func (s *Service) SelectVersion(ctx context.Context, v postgres.ResumeVersion) error {
	return s.db.WithContext(ctx).Transaction(func(tx *gorm.DB) error {
		var doc postgres.ResumeDocument
		if err := tx.Clauses(clause.Locking{Strength: "UPDATE"}).Select("id").Where("id = ?", v.DocumentID).Take(&doc).Error; err != nil {
			return err
		}
		q := tx.Model(&doc).Where("EXISTS (SELECT 1 FROM resume_versions WHERE id = ?)", v.ID).Update("current_version_id", v.ID)
		if q.Error != nil {
			return q.Error
		}
		if q.RowsAffected == 0 {
			return gorm.ErrRecordNotFound
		}
		return nil
	})
}

func (s *Service) Document(ctx context.Context, owner, id string) (postgres.ResumeDocument, error) {
	var doc postgres.ResumeDocument
	err := s.db.WithContext(ctx).Where("id = ? AND owner_id = ?", id, owner).Take(&doc).Error
	return doc, err
}

func (s *Service) Detail(ctx context.Context, doc postgres.ResumeDocument) (Detail, error) {
	detail := Detail{ResumeDocument: doc, Versions: []postgres.ResumeVersion{}}
	db := s.db.WithContext(ctx)
	if err := db.Preload("Pages", pageSummary).
		Where("document_id = ?", doc.ID).Order("version_no DESC").Find(&detail.Versions).Error; err != nil {
		return detail, err
	}
	return detail, nil
}

func (s *Service) ownedVersions(ctx context.Context, owner string) *gorm.DB {
	db := s.db.WithContext(ctx)
	owned := db.Model(&postgres.ResumeDocument{}).Select("id").Where("owner_id = ?", owner)
	return db.Model(&postgres.ResumeVersion{}).Where("document_id IN (?)", owned)
}

func (s *Service) OwnedVersion(ctx context.Context, owner, id string) (postgres.ResumeVersion, error) {
	var version postgres.ResumeVersion
	err := s.ownedVersions(ctx, owner).Where("id = ?", id).Take(&version).Error
	return version, err
}

func (s *Service) Rename(ctx context.Context, id, name string) error {
	return s.db.WithContext(ctx).Model(&postgres.ResumeVersion{}).Where("id = ?", id).Update("name", name).Error
}

func pageSummary(db *gorm.DB) *gorm.DB {
	return db.Select("version_id", "page_no", "width", "height", "ocr_status").Order("page_no")
}

func (s *Service) PageStates(ctx context.Context, versionID string) ([]postgres.ResumePage, error) {
	var pages []postgres.ResumePage
	err := pageSummary(s.db.WithContext(ctx)).Where("version_id = ?", versionID).Find(&pages).Error
	return pages, err
}

func (s *Service) UploadParent(ctx context.Context, owner, docID, requested string) (postgres.ResumeVersion, error) {
	var version postgres.ResumeVersion
	db := s.ownedVersions(ctx, owner).Where("document_id = ?", docID)
	if requested != "" {
		db = db.Where("id = ?", requested)
	} else {
		db = db.Where("id = (SELECT current_version_id FROM resume_documents WHERE id = ?)", docID)
	}
	err := db.Take(&version).Error
	return version, err
}

func (s *Service) CreateUpload(ctx context.Context, owner, title string, asset render.Asset) (Summary, error) {
	title = strings.TrimSpace(title)
	if title == "" {
		name := asset.OriginalName
		title = strings.TrimSpace(strings.TrimSuffix(name, filepath.Ext(name)))
	}
	if title == "" {
		title = "未命名简历"
	}
	if utf8.RuneCountInString(title) > 120 {
		title = string([]rune(title)[:120])
	}
	doc := postgres.ResumeDocument{ID: uuid.NewString(), OwnerID: owner, Title: title}
	version := versionFrom(asset, doc.ID, "upload", 1, nil)
	doc.CurrentVersionID = version.ID
	err := s.db.WithContext(ctx).Transaction(func(tx *gorm.DB) error {
		if err := tx.Create(&doc).Error; err != nil {
			return err
		}
		return createVersion(tx, &version)
	})
	return Summary{ResumeDocument: doc, VersionCount: 1}, err
}

func (s *Service) AddVersion(ctx context.Context, parent postgres.ResumeVersion, asset render.Asset) (result postgres.ResumeVersion, err error) {
	err = s.db.WithContext(ctx).Transaction(func(tx *gorm.DB) error {
		result, err = appendVersion(tx, parent, asset, "upload")
		return err
	})
	return
}

func appendVersion(tx *gorm.DB, parent postgres.ResumeVersion, asset render.Asset, source string) (postgres.ResumeVersion, error) {
	var doc postgres.ResumeDocument
	err := tx.Clauses(clause.Locking{Strength: "UPDATE"}).Where("id = ?", parent.DocumentID).Take(&doc).Error
	if err != nil {
		return postgres.ResumeVersion{}, err
	}
	var latest postgres.ResumeVersion
	if err := tx.Select("version_no").Where("document_id = ?", doc.ID).Order("version_no DESC").Take(&latest).Error; err != nil {
		return postgres.ResumeVersion{}, err
	}
	version := versionFrom(asset, doc.ID, source, latest.VersionNo+1, &parent.ID)
	if err := createVersion(tx, &version); err != nil {
		return postgres.ResumeVersion{}, err
	}
	update := tx.Model(&doc)
	if source == "ai" {
		update = update.Where("current_version_id = ?", parent.ID)
	}
	return version, update.Update("current_version_id", version.ID).Error
}

func versionFrom(asset render.Asset, documentID, source string, no int, parent *string) postgres.ResumeVersion {
	id := uuid.NewString()
	pages := make([]postgres.ResumePage, 0, len(asset.Pages))
	for _, p := range asset.Pages {
		pages = append(pages, postgres.ResumePage{VersionID: id, PageNo: p.No, Width: p.Width, Height: p.Height})
	}
	return postgres.ResumeVersion{ID: id, DocumentID: documentID, VersionNo: no, ParentVersionID: parent, Source: source,
		OriginalName: asset.OriginalName, StorageKey: asset.ID, Pages: pages}
}

func createVersion(tx *gorm.DB, version *postgres.ResumeVersion) error {
	if err := tx.Omit("Pages").Create(version).Error; err != nil {
		return err
	}
	return tx.Create(&version.Pages).Error
}
