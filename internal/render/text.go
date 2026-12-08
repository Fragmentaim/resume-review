package render

import (
	"context"
	"encoding/xml"
	"errors"
	"fmt"
	"io"
	"math"
	"os/exec"
	"strings"
	"time"
	"unicode"
)

// Box uses the same top-left, normalized coordinates as the rendered page.
type Box struct {
	X      float64 `json:"x"`
	Y      float64 `json:"y"`
	Width  float64 `json:"width"`
	Height float64 `json:"height"`
}

type TextBlock struct {
	ID     string
	PageNo int
	Text   string
	Box    Box
	words  []textWord
}

type textWord struct {
	text string
	box  Box
}

type textLine struct {
	words []textWord
	box   Box
}

type pdfWord struct {
	Text string  `xml:",chardata"`
	Left float64 `xml:"xMin,attr"`
	Top  float64 `xml:"yMin,attr"`
	End  float64 `xml:"xMax,attr"`
	Base float64 `xml:"yMax,attr"`
}

type pdfTextPage struct {
	Width  float64 `xml:"width,attr"`
	Height float64 `xml:"height,attr"`
	Lines  []struct {
		Words []pdfWord `xml:"word"`
	} `xml:"flow>block>line"`
}

func (s *Service) TextBlocks(ctx context.Context, key string, pages []Page) ([]TextBlock, error) {
	ctx, cancel := context.WithTimeout(ctx, 12*time.Second)
	defer cancel()
	cmd := exec.CommandContext(ctx, "pdftotext", "-enc", "UTF-8", "-bbox-layout", s.Path(key), "-")
	output, err := cmd.StdoutPipe()
	if err != nil {
		return nil, err
	}
	if err := cmd.Start(); err != nil {
		return nil, err
	}
	const maxTextXML = 8 << 20
	blocks, parseErr := readTextBlocks(io.LimitReader(output, maxTextXML), pages)
	if parseErr != nil {
		cancel()
	}
	waitErr := cmd.Wait()
	if parseErr != nil {
		return nil, parseErr
	}
	return blocks, waitErr
}

func readTextBlocks(input io.Reader, pages []Page) ([]TextBlock, error) {
	var document struct {
		Pages []pdfTextPage `xml:"body>doc>page"`
	}
	if err := xml.NewDecoder(input).Decode(&document); err != nil {
		return nil, err
	}
	if len(document.Pages) != len(pages) {
		return nil, errors.New("文字层与页图页数不一致")
	}
	var blocks []TextBlock
	for i, page := range document.Pages {
		image := pages[i]
		if page.Width <= 0 || page.Height <= 0 || image.Width <= 0 || image.Height <= 0 {
			continue
		}
		// The raster size is rounded to whole pixels.
		if math.Abs(page.Width/page.Height*float64(image.Height)-float64(image.Width)) > 2 {
			continue
		}
		var lines []textLine
		for _, item := range page.Lines {
			line := textLine{}
			for _, word := range item.Words {
				left, top := math.Max(0, word.Left/page.Width), math.Max(0, word.Top/page.Height)
				right, bottom := math.Min(1, word.End/page.Width), math.Min(1, word.Base/page.Height)
				if !(right > left && bottom > top) || strings.TrimSpace(word.Text) == "" {
					continue
				}
				box := Box{X: left, Y: top, Width: right - left, Height: bottom - top}
				if len(line.words) == 0 {
					line.box = box
				} else {
					line.box = enclosingBox(line.box, box)
				}
				line.words = append(line.words, textWord{text: word.Text, box: box})
			}
			if len(line.words) > 0 {
				lines = append(lines, line)
			}
		}
		blocks = append(blocks, combineTextLines(image.No, lines, page.Width/page.Height)...)
	}
	return blocks, nil
}

func combineTextLines(page int, lines []textLine, aspect float64) []TextBlock {
	var blocks []TextBlock
	for i := 0; i < len(lines); {
		first := lines[i]
		end := i + 1
		words := first.words
		box := first.box
		if len(first.words) > 1 && isBullet(first.words[0].text) {
			bodyX := first.words[1].box.X
			for end < len(lines) && isContinuation(lines[end-1], lines[end], bodyX, aspect) {
				words = append(words, lines[end].words...)
				box = enclosingBox(box, lines[end].box)
				end++
			}
		}
		var text strings.Builder
		for j, word := range words {
			if j > 0 {
				text.WriteByte(' ')
			}
			text.WriteString(word.text)
		}
		blocks = append(blocks, TextBlock{
			ID: fmt.Sprintf("P%d-B%02d", page, len(blocks)+1), PageNo: page, Text: text.String(), Box: box, words: words,
		})
		i = end
	}
	return blocks
}

func isBullet(text string) bool {
	switch text {
	case "•", "●", "▪", "◦", "‣", "∙", "·", "–", "-":
		return true
	default:
		return false
	}
}

func isContinuation(previous, next textLine, bodyX, aspect float64) bool {
	lineHeight := previous.box.Height
	gap := next.box.Y - previous.box.Y - lineHeight
	return !isBullet(next.words[0].text) &&
		gap >= -0.15*lineHeight && gap <= 0.85*lineHeight &&
		next.box.Height >= 0.8*lineHeight && next.box.Height <= 1.25*lineHeight &&
		math.Abs(next.box.X-bodyX)*aspect <= 0.4*lineHeight
}

func enclosingBox(a, b Box) Box {
	x, y := math.Min(a.X, b.X), math.Min(a.Y, b.Y)
	return Box{X: x, Y: y, Width: math.Max(a.X+a.Width, b.X+b.Width) - x, Height: math.Max(a.Y+a.Height, b.Y+b.Height) - y}
}

// Locate narrows a block to the union of the text fragments matched by a unique quote.
func (b TextBlock) Locate(quote string) (Box, error) {
	needle := matchText(quote)
	if needle == "" {
		return b.Box, nil
	}
	var text strings.Builder
	offsets := make([]int, 0, len(b.words)+1)
	for _, word := range b.words {
		offsets = append(offsets, text.Len())
		text.WriteString(matchText(word.text))
	}
	offsets = append(offsets, text.Len())
	haystack := text.String()
	start := strings.Index(haystack, needle)
	if start < 0 {
		return Box{}, fmt.Errorf("%s 中找不到这段原文，请按编号索引复制原文", b.ID)
	}
	if strings.Contains(haystack[start+1:], needle) {
		return Box{}, fmt.Errorf("%s 中出现多次，请提供更长的原文", b.ID)
	}
	end := start + len(needle)
	var box Box
	for i, word := range b.words {
		if offsets[i] >= end || offsets[i+1] <= start {
			continue
		}
		if box.Width == 0 {
			box = word.box
		} else {
			box = enclosingBox(box, word.box)
		}
	}
	return box, nil
}

func matchText(text string) string {
	return strings.Map(func(r rune) rune {
		if unicode.IsSpace(r) {
			return -1
		}
		return unicode.ToLower(r)
	}, text)
}
