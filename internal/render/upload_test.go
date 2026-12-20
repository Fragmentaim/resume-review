package render

import (
	"bytes"
	"errors"
	"image"
	"image/color"
	"image/jpeg"
	"image/png"
	"os"
	"os/exec"
	"testing"

	"github.com/disintegration/imaging"
)

func TestPhotoAndOriginal(t *testing.T) {
	s, err := New(t.TempDir(), "")
	if err != nil {
		t.Fatal(err)
	}
	img := image.NewRGBA(image.Rect(0, 0, 60, 30))
	img.Set(59, 0, color.White)
	for _, name := range []string{"中文.png", "photo.JPG", "photo.jpeg"} {
		var buf bytes.Buffer
		if name == "中文.png" {
			err = png.Encode(&buf, img)
		} else {
			err = jpeg.Encode(&buf, img, nil)
		}
		if err != nil {
			t.Fatal(err)
		}
		asset, err := s.Upload(t.Context(), name, buf.Bytes())
		if err != nil {
			t.Fatal(err)
		}
		raw, err := os.ReadFile(s.Path(OriginalKey(asset.ID, asset.OriginalName)))
		if err != nil || !bytes.Equal(raw, buf.Bytes()) || asset.OriginalName != name || len(asset.Pages) != 1 {
			t.Fatalf("original changed: %+v %v", asset, err)
		}
		key := PageKey(asset.ID, 1)
		err = s.RotatePhoto(key, 90)
		if err != nil {
			t.Fatal(err)
		}
		rotated, err := imaging.Open(s.Path(key))
		if err != nil || rotated.Bounds().Size() != image.Pt(30, 60) {
			t.Fatalf("wrong rotation: %v", err)
		}
		if name == "中文.png" && color.GrayModel.Convert(rotated.At(0, 0)).(color.Gray).Y != 255 {
			t.Error("rotated in the wrong direction")
		}
	}
}

func TestUploadRejectsMismatchedContent(t *testing.T) {
	s, err := New(t.TempDir(), "")
	if err != nil {
		t.Fatal(err)
	}
	for _, name := range []string{"fake.docx", "fake.jpg", "fake.xls", "fake.pptx", "bad.pdf", "bad.html"} {
		if _, err := s.Upload(t.Context(), name, []byte("not a resume")); !errors.Is(err, ErrUpload) && !errors.Is(err, ErrPDF) {
			t.Errorf("%s: %v", name, err)
		}
	}
}

func TestPDFUpload(t *testing.T) {
	for _, bin := range []string{"pdfinfo", "pdftoppm"} {
		if _, err := exec.LookPath(bin); err != nil {
			t.Skip(err)
		}
	}
	s, err := New(t.TempDir(), "")
	if err != nil {
		t.Fatal(err)
	}
	data, err := os.ReadFile("../../testdata/sample.pdf")
	if err != nil {
		t.Fatal(err)
	}
	asset, err := s.Upload(t.Context(), "sample.pdf", data)
	if err != nil {
		t.Fatal(err)
	}
	if OriginalKey(asset.ID, asset.OriginalName) != PDFKey(asset.ID) || len(asset.Pages) != 1 || asset.Pages[0].Height == 0 {
		t.Fatalf("bad PDF upload: %+v", asset)
	}
}

func TestPageFilenames(t *testing.T) {
	if got := PageKey("dir", 1); got != "dir/page-1.png" {
		t.Fatal(got)
	}
	if got := OriginalKey("dir", "项目.DOCX"); got != "dir/resume.docx" {
		t.Fatal(got)
	}
}
