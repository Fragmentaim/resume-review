package render

import (
	"context"
	"encoding/base64"
	"errors"
	"fmt"
	"image"
	_ "image/png"
	"os"
	"os/exec"
	"path/filepath"
	"runtime"
	"sort"
	"strconv"
	"strings"
	"time"

	"github.com/chromedp/cdproto/emulation"
	"github.com/chromedp/cdproto/page"
	"github.com/chromedp/chromedp"
	"github.com/google/uuid"
)

const MaxUpload = 10 << 20
const MaxPages = 20

var (
	ErrPDF   = errors.New("文件必须是有效、未加密的 PDF")
	ErrPages = errors.New("PDF 最多支持 20 页")
	ErrDraft = errors.New("改稿需要有效的 HTML 和 CSS，渲染后不得超过 20 页")
)

type Page struct {
	No, Width, Height int
}

type Asset struct {
	ID, OriginalName string
	Pages            []Page
}

func OriginalKey(dir, name string) string {
	return filepath.Join(dir, "resume"+strings.ToLower(filepath.Ext(name)))
}
func PDFKey(dir string) string  { return filepath.Join(dir, "resume.pdf") }
func HTMLKey(dir string) string { return filepath.Join(dir, "resume.html") }
func PageKey(dir string, page int) string {
	return filepath.Join(dir, fmt.Sprintf("page-%d.png", page))
}
func IsPhoto(name string) bool {
	switch strings.ToLower(filepath.Ext(name)) {
	case ".jpg", ".jpeg", ".png":
		return true
	}
	return false
}

type Service struct {
	root, chrome string
}

func New(root, chrome string) (*Service, error) {
	dir, err := filepath.Abs(root)
	if err != nil {
		return nil, err
	}
	if err := os.MkdirAll(dir, 0700); err != nil {
		return nil, err
	}
	return &Service{root: dir, chrome: chrome}, nil
}

func (s *Service) ModelImages(keys []string) ([]string, error) {
	images := make([]string, len(keys))
	for i, key := range keys {
		image, err := os.ReadFile(s.Path(key))
		if err != nil {
			return nil, err
		}
		images[i] = base64.StdEncoding.EncodeToString(image)
	}
	return images, nil
}

func (s *Service) Path(key string) string { return filepath.Join(s.root, key) }

func (s *Service) Discard(asset Asset) {
	if _, err := uuid.Parse(asset.ID); err == nil {
		_ = os.RemoveAll(s.Path(asset.ID))
	}
}

func (s *Service) newAsset() (Asset, error) {
	asset := Asset{ID: uuid.NewString()}
	return asset, os.Mkdir(s.Path(asset.ID), 0700)
}

func (s *Service) storeDraft(ctx context.Context, pdf []byte, markup string) (asset Asset, err error) {
	asset, err = s.newAsset()
	if err != nil {
		return asset, err
	}
	defer func() {
		if err != nil {
			s.Discard(asset)
		}
	}()
	if err = os.WriteFile(s.Path(PDFKey(asset.ID)), pdf, 0600); err != nil {
		return asset, err
	}
	if err = os.WriteFile(s.Path(HTMLKey(asset.ID)), []byte(markup), 0600); err != nil {
		return asset, err
	}
	asset.Pages, err = s.rasterize(ctx, asset)
	return asset, err
}

func (s *Service) rasterize(ctx context.Context, asset Asset) ([]Page, error) {
	ctx, cancel := context.WithTimeout(ctx, 60*time.Second)
	defer cancel()
	pdf := s.Path(PDFKey(asset.ID))
	output, err := exec.CommandContext(ctx, "pdfinfo", "-enc", "UTF-8", pdf).Output()
	if err != nil {
		if errors.Is(err, exec.ErrNotFound) {
			return nil, err
		}
		if ctx.Err() != nil {
			return nil, ctx.Err()
		}
		return nil, ErrPDF
	}
	pageCount := 0
	for _, line := range strings.Split(string(output), "\n") {
		if value, ok := strings.CutPrefix(line, "Pages:"); ok {
			pageCount, _ = strconv.Atoi(strings.TrimSpace(value))
		}
	}
	if pageCount > MaxPages {
		return nil, ErrPages
	}
	if pageCount < 1 {
		return nil, ErrPDF
	}
	prefix := s.Path(filepath.Join(asset.ID, "page"))
	cmd := exec.CommandContext(ctx, "pdftoppm", "-png", "-scale-to", "1500", pdf, prefix)
	if err := cmd.Run(); err != nil {
		if errors.Is(err, exec.ErrNotFound) {
			return nil, err
		}
		if ctx.Err() != nil {
			return nil, ctx.Err()
		}
		return nil, ErrPDF
	}
	paths, err := filepath.Glob(prefix + "-*.png")
	if err != nil {
		return nil, err
	}
	sort.Strings(paths)
	if len(paths) != pageCount {
		return nil, ErrPDF
	}
	pages := make([]Page, 0, len(paths))
	for i, path := range paths {
		// Poppler pads page numbers for documents of ten pages or more.
		dest := s.Path(PageKey(asset.ID, i+1))
		if path != dest {
			if err := os.Rename(path, dest); err != nil {
				return nil, err
			}
		}
		file, err := os.Open(dest)
		if err != nil {
			return nil, err
		}
		cfg, _, err := image.DecodeConfig(file)
		_ = file.Close()
		if err != nil {
			return nil, err
		}
		pages = append(pages, Page{No: i + 1, Width: cfg.Width, Height: cfg.Height})
	}
	return pages, nil
}

func (s *Service) Draft(ctx context.Context, markup, css string) (Asset, error) {
	if markup == "" || strings.Contains(strings.ToLower(css), "</style") {
		return Asset{}, ErrDraft
	}
	html, err := staticHTML(markup, css)
	if err != nil {
		return Asset{}, err
	}
	opts := append([]chromedp.ExecAllocatorOption{}, chromedp.DefaultExecAllocatorOptions[:]...)
	opts = append(opts, chromedp.Flag("disable-background-networking", true), chromedp.Flag("disable-dev-shm-usage", true))
	path := s.chrome
	if path == "" && runtime.GOOS == "windows" {
		for _, candidate := range []string{
			filepath.Join(os.Getenv("ProgramFiles"), "Google", "Chrome", "Application", "chrome.exe"),
			filepath.Join(os.Getenv("ProgramFiles(x86)"), "Microsoft", "Edge", "Application", "msedge.exe"),
		} {
			if _, err := os.Stat(candidate); err == nil {
				path = candidate
				break
			}
		}
	}
	if path != "" {
		opts = append(opts, chromedp.ExecPath(path))
	}
	if os.Getenv("CHROME_NO_SANDBOX") == "true" {
		opts = append(opts, chromedp.NoSandbox)
	}
	timed, cancel := context.WithTimeout(ctx, 50*time.Second)
	defer cancel()
	allocator, closeAllocator := chromedp.NewExecAllocator(timed, opts...)
	defer closeAllocator()
	tab, closeTab := chromedp.NewContext(allocator)
	defer closeTab()
	uri := "data:text/html;charset=utf-8;base64," + base64.StdEncoding.EncodeToString([]byte(html))
	var pdf []byte
	err = chromedp.Run(tab, emulation.SetScriptExecutionDisabled(true), chromedp.Navigate(uri), chromedp.ActionFunc(func(ctx context.Context) error {
		var err error
		pdf, _, err = page.PrintToPDF().WithPrintBackground(true).WithPreferCSSPageSize(true).
			WithPaperWidth(8.2677).WithPaperHeight(11.6929).
			WithMarginTop(.42).WithMarginBottom(.42).WithMarginLeft(.45).WithMarginRight(.45).Do(ctx)
		return err
	}))
	if err != nil {
		return Asset{}, fmt.Errorf("Chromium 渲染失败: %w", err)
	}
	return s.storeDraft(ctx, pdf, html)
}
