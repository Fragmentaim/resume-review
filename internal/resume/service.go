package resume

import (
	"context"
	"errors"
	"path/filepath"
	"strings"
	"time"
	"unicode/utf8"

	"github.com/Fragmentaim/resume-review/internal/postgres"
	"github.com/Fragmentaim/resume-review/internal/render"
	"github.com/google/uuid"
	"gorm.io/gorm"
	"gorm.io/gorm/clause"
)

type Service struct{ db *gorm.DB }

func New(db *gorm.DB) *Service { return &Service{db: db} }

type Summary struct {
	postgres.ResumeDocument
	LatestVersionID string `json:"latestVersionId"`
	VersionCount    int64  `json:"versionCount"`
}

type Detail struct {
	postgres.ResumeDocument
	Versions []postgres.ResumeVersion `json:"versions"`
	Runs     []postgres.WorkflowRun   `json:"runs"`
}

func (s *Service) List(ctx context.Context, owner string) ([]Summary, error) {
	docs := []postgres.ResumeDocument{}
	db := s.db.WithContext(ctx)
	if err := db.Where("owner_id = ?", owner).Order("updated_at DESC, id DESC").Find(&docs).Error; err != nil {
		return nil, err
	}
	result := make([]Summary, len(docs))
	if len(docs) == 0 {
		return result, nil
	}
	ids := make([]string, len(docs))
	indexes := make(map[string]int, len(docs))
	for i, doc := range docs {
		result[i].ResumeDocument = doc
		ids[i] = doc.ID
		indexes[doc.ID] = i
	}
	var aggregates []struct {
		DocumentID   string
		VersionCount int64
	}
	if err := db.Model(&postgres.ResumeVersion{}).Select("document_id, COUNT(*) AS version_count").Where("document_id IN ?", ids).Group("document_id").Scan(&aggregates).Error; err != nil {
		return nil, err
	}
	for _, row := range aggregates {
		result[indexes[row.DocumentID]].VersionCount = row.VersionCount
	}
	var latest []postgres.ResumeVersion
	maxima := db.Model(&postgres.ResumeVersion{}).Select("document_id, MAX(version_no) AS version_no").Where("document_id IN ?", ids).Group("document_id")
	if err := db.Model(&postgres.ResumeVersion{}).
		Select("resume_versions.id, resume_versions.document_id").
		Joins("JOIN (?) AS latest ON latest.document_id = resume_versions.document_id AND latest.version_no = resume_versions.version_no", maxima).Scan(&latest).Error; err != nil {
		return nil, err
	}
	for _, row := range latest {
		result[indexes[row.DocumentID]].LatestVersionID = row.ID
	}
	return result, nil
}

func (s *Service) Document(ctx context.Context, owner, id string) (postgres.ResumeDocument, error) {
	var doc postgres.ResumeDocument
	err := s.db.WithContext(ctx).Where("id = ? AND owner_id = ?", id, owner).Take(&doc).Error
	return doc, err
}

func (s *Service) Detail(ctx context.Context, doc postgres.ResumeDocument) (Detail, error) {
	detail := Detail{ResumeDocument: doc, Versions: []postgres.ResumeVersion{}, Runs: []postgres.WorkflowRun{}}
	db := s.db.WithContext(ctx)
	if err := db.Preload("Pages", pageSummary).
		Where("document_id = ?", doc.ID).Order("version_no DESC").Find(&detail.Versions).Error; err != nil {
		return detail, err
	}
	ids := db.Model(&postgres.ResumeVersion{}).Select("id").Where("document_id = ?", doc.ID)
	err := db.Where("version_id IN (?)", ids).Order("created_at DESC, id DESC").Find(&detail.Runs).Error
	return detail, err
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

func (s *Service) WithPages(ctx context.Context, id string) (postgres.ResumeVersion, error) {
	var version postgres.ResumeVersion
	err := s.db.WithContext(ctx).Preload("Pages", func(tx *gorm.DB) *gorm.DB { return tx.Order("page_no") }).
		Where("id = ?", id).Take(&version).Error
	return version, err
}

func (s *Service) Page(ctx context.Context, id string, page int) (postgres.ResumePage, error) {
	var result postgres.ResumePage
	err := s.db.WithContext(ctx).Select("image_key").Where("version_id = ? AND page_no = ?", id, page).Take(&result).Error
	return result, err
}

func pageSummary(db *gorm.DB) *gorm.DB {
	return db.Select("version_id", "page_no", "width", "height", "ocr_status").Order("page_no")
}

func (s *Service) PageStates(ctx context.Context, versionID string) ([]postgres.ResumePage, error) {
	var pages []postgres.ResumePage
	err := pageSummary(s.db.WithContext(ctx)).Where("version_id = ?", versionID).Find(&pages).Error
	return pages, err
}

func (s *Service) RetryOCR(ctx context.Context, versionID string) error {
	return s.db.WithContext(ctx).Model(&postgres.ResumePage{}).
		Where("version_id = ? AND ocr_status = 'failed'", versionID).
		Updates(map[string]any{"ocr_status": "queued", "ocr_job_id": ""}).Error
}

func (s *Service) UploadParent(ctx context.Context, owner, docID, requested string) (postgres.ResumeVersion, error) {
	var version postgres.ResumeVersion
	db := s.ownedVersions(ctx, owner).Where("document_id = ?", docID)
	if requested != "" {
		db = db.Where("id = ?", requested)
	}
	err := db.Order("version_no DESC").Take(&version).Error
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
	version := versionFrom(asset, doc.ID, "upload", 1, nil, nil)
	err := s.db.WithContext(ctx).Transaction(func(tx *gorm.DB) error {
		if err := tx.Create(&doc).Error; err != nil {
			return err
		}
		return createVersion(tx, &version)
	})
	return Summary{ResumeDocument: doc, LatestVersionID: version.ID, VersionCount: 1}, err
}

func (s *Service) AddVersion(ctx context.Context, parent postgres.ResumeVersion, asset render.Asset) (result postgres.ResumeVersion, err error) {
	err = s.db.WithContext(ctx).Transaction(func(tx *gorm.DB) error {
		result, err = s.AppendVersion(tx, parent, asset, "upload", nil)
		return err
	})
	return
}

// AppendVersion runs in the caller's transaction so a revision and its run result commit together.
func (s *Service) AppendVersion(tx *gorm.DB, parent postgres.ResumeVersion, asset render.Asset, source string, runID *string) (postgres.ResumeVersion, error) {
	var doc postgres.ResumeDocument
	err := tx.Clauses(clause.Locking{Strength: "UPDATE"}).Where("id = ?", parent.DocumentID).Take(&doc).Error
	if err != nil {
		return postgres.ResumeVersion{}, err
	}
	var latest postgres.ResumeVersion
	if err := tx.Select("version_no").Where("document_id = ?", doc.ID).Order("version_no DESC").Take(&latest).Error; err != nil {
		return postgres.ResumeVersion{}, err
	}
	version := versionFrom(asset, doc.ID, source, latest.VersionNo+1, &parent.ID, runID)
	if err := createVersion(tx, &version); err != nil {
		return postgres.ResumeVersion{}, err
	}
	return version, tx.Model(&doc).Update("updated_at", time.Now()).Error
}

func versionFrom(asset render.Asset, documentID, source string, no int, parent, runID *string) postgres.ResumeVersion {
	id := uuid.NewString()
	pages := make([]postgres.ResumePage, 0, len(asset.Pages))
	for _, p := range asset.Pages {
		pages = append(pages, postgres.ResumePage{VersionID: id, PageNo: p.No, ImageKey: p.Key, Width: p.Width, Height: p.Height})
	}
	version := postgres.ResumeVersion{ID: id, DocumentID: documentID, VersionNo: no, ParentVersionID: parent, Source: source,
		OriginalName: asset.OriginalName, OriginalKey: asset.OriginalKey,
		PDFKey: asset.PDFKey, HTMLKey: asset.HTMLKey, CSSKey: asset.CSSKey, GeneratedByRunID: runID, Pages: pages}
	if source == "ai" {
		version.RenderID = asset.ID
	}
	return version
}

func createVersion(tx *gorm.DB, version *postgres.ResumeVersion) error {
	if len(version.Pages) == 0 {
		return errors.New("简历缺少可预览的页面")
	}
	if err := tx.Omit("Pages").Create(version).Error; err != nil {
		return err
	}
	return tx.Create(&version.Pages).Error
}
