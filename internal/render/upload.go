package render

import (
	"archive/zip"
	"bytes"
	"context"
	"errors"
	"fmt"
	"image"
	"net/url"
	"os"
	"os/exec"
	"path/filepath"
	"strings"
	"time"

	"github.com/disintegration/imaging"
)

var (
	ErrUpload  = errors.New("请上传有效的 PDF、Word、Excel、PowerPoint、JPG 或 PNG 文件")
	ErrConvert = errors.New("Office 文件转换失败，请检查文件是否损坏或加密")
)

func (s *Service) Upload(ctx context.Context, name string, data []byte) (asset Asset, err error) {
	ext := strings.ToLower(filepath.Ext(name))
	if err := checkFormat(ext, data); err != nil {
		return Asset{}, err
	}
	asset, err = s.newAsset()
	if err != nil {
		return asset, err
	}
	defer func() {
		if err != nil {
			s.Discard(asset)
		}
	}()
	asset.OriginalName = filepath.Base(strings.ReplaceAll(name, "\\", "/"))
	asset.OriginalKey = filepath.Join(asset.ID, "resume"+ext)
	if err = os.WriteFile(s.Path(asset.OriginalKey), data, 0600); err != nil {
		return asset, err
	}
	if ext == ".png" || ext == ".jpg" || ext == ".jpeg" {
		page, err := s.photo(asset)
		if err != nil {
			return asset, err
		}
		asset.Pages = []Page{page}
		return asset, nil
	}
	asset.PDFKey = filepath.Join(asset.ID, "resume.pdf")
	if ext != ".pdf" {
		if err = s.convertOffice(ctx, asset); err != nil {
			return asset, err
		}
	}
	asset.Pages, err = s.rasterize(ctx, asset)
	return asset, err
}

func checkFormat(ext string, data []byte) error {
	switch ext {
	case ".pdf":
		if !bytes.HasPrefix(data, []byte("%PDF-")) {
			return ErrPDF
		}
	case ".jpg", ".jpeg", ".png":
		cfg, kind, err := image.DecodeConfig(bytes.NewReader(data))
		if err != nil || !(kind == "jpeg" && ext != ".png" || kind == "png" && ext == ".png") {
			return ErrUpload
		}
		// Compressed image bytes do not bound the memory needed to decode a photo.
		if int64(cfg.Width)*int64(cfg.Height) > 50_000_000 {
			return ErrUpload
		}
	case ".doc", ".xls", ".ppt":
		if !bytes.HasPrefix(data, []byte{0xd0, 0xcf, 0x11, 0xe0, 0xa1, 0xb1, 0x1a, 0xe1}) {
			return ErrUpload
		}
	case ".docx", ".xlsx", ".pptx":
		z, err := zip.NewReader(bytes.NewReader(data), int64(len(data)))
		if err != nil {
			return ErrUpload
		}
		entry := map[string]string{".docx": "word/document.xml", ".xlsx": "xl/workbook.xml", ".pptx": "ppt/presentation.xml"}[ext]
		for _, f := range z.File {
			if f.Name == entry {
				return nil
			}
		}
		return ErrUpload
	default:
		return ErrUpload
	}
	return nil
}

func (s *Service) convertOffice(ctx context.Context, asset Asset) error {
	ctx, cancel := context.WithTimeout(ctx, 60*time.Second)
	defer cancel()
	dir := s.Path(asset.ID)
	// Concurrent conversions must not share a LibreOffice profile or process.
	profile := filepath.Join(dir, "profile")
	defer os.RemoveAll(profile)
	u := url.URL{Scheme: "file", Path: filepath.ToSlash(profile)}
	cmd := exec.CommandContext(ctx, "soffice", "-env:UserInstallation="+u.String(), "--headless", "--convert-to", "pdf", "--outdir", dir, s.Path(asset.OriginalKey))
	if err := cmd.Run(); err != nil {
		return fmt.Errorf("soffice: %w", err)
	}
	// soffice can report a failed document import with exit status 0.
	_, err := os.Stat(s.Path(asset.PDFKey))
	if errors.Is(err, os.ErrNotExist) {
		return ErrConvert
	}
	return err
}

func (s *Service) photo(asset Asset) (Page, error) {
	img, err := imaging.Open(s.Path(asset.OriginalKey), imaging.AutoOrientation(true))
	if err != nil {
		return Page{}, ErrUpload
	}
	const maxSide = 3000
	if max(img.Bounds().Dx(), img.Bounds().Dy()) > maxSide {
		img = imaging.Fit(img, maxSide, maxSide, imaging.Lanczos)
	}
	page := Page{Key: filepath.Join(asset.ID, "page-1.png"), No: 1, Width: img.Bounds().Dx(), Height: img.Bounds().Dy()}
	return page, imaging.Save(img, s.Path(page.Key))
}

// RotatePhoto applies Paddle's counter-clockwise orientation correction to the
// same pixels used by the preview and agents. The original download is unchanged.
func (s *Service) RotatePhoto(key string, angle int) (string, error) {
	img, err := imaging.Open(s.Path(key))
	if err != nil {
		return "", err
	}
	switch angle {
	case 90:
		img = imaging.Rotate90(img)
	case 180:
		img = imaging.Rotate180(img)
	case 270:
		img = imaging.Rotate270(img)
	default:
		return "", fmt.Errorf("invalid page rotation %d", angle)
	}
	out := filepath.Join(filepath.Dir(key), "upright.png")
	return out, imaging.Save(img, s.Path(out))
}
