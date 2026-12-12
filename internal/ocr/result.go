package ocr

import (
	"errors"
	"fmt"
	"math"
	"strings"
)

// Quad uses fractions of the displayed page, measured from the top left.
type Quad [4][2]float64

type Block struct {
	ID    string `json:"id"`
	Label string `json:"label"`
	Text  string `json:"text"`
	Order *int   `json:"order"`
	Quad  Quad   `json:"quad"`
}

type Result struct {
	Angle  int
	Blocks []Block
}

type pageResult struct {
	Width        int `json:"width"`
	Height       int `json:"height"`
	Preprocessor struct {
		Angle int `json:"angle"`
	} `json:"doc_preprocessor_res"`
	Blocks []struct {
		Label string       `json:"block_label"`
		Text  string       `json:"block_content"`
		Order *int         `json:"block_order"`
		Quad  [][2]float64 `json:"block_quad"`
	} `json:"parsing_res_list"`
}

func (p pageResult) normalize(page int) (Result, error) {
	if p.Width <= 0 || p.Height <= 0 || p.Blocks == nil {
		return Result{}, errors.New("OCR 缺少页面尺寸或段落列表")
	}
	out := Result{Angle: p.Preprocessor.Angle, Blocks: make([]Block, 0, len(p.Blocks))}
	// block_order can be null for headers. Keep the provider's reading sequence
	// and use the list position to assign unique references within a version.
	for i, item := range p.Blocks {
		text := strings.TrimSpace(item.Text)
		if text == "" {
			continue
		}
		var quad Quad
		if len(item.Quad) != len(quad) {
			return Result{}, fmt.Errorf("OCR 第 %d 块缺少四边形坐标", i+1)
		}
		for j, point := range item.Quad {
			quad[j] = [2]float64{fraction(point[0], p.Width), fraction(point[1], p.Height)}
		}
		out.Blocks = append(out.Blocks, Block{
			ID: fmt.Sprintf("P%d-B%02d", page, i+1), Label: item.Label, Text: text, Order: item.Order, Quad: quad,
		})
	}
	return out, nil
}

// Layout detection can place a corner a fraction of a pixel outside the image.
func fraction(px float64, size int) float64 {
	return math.Round(max(0, min(px/float64(size), 1))*1e6) / 1e6
}
