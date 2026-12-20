package ocr

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"mime/multipart"
	"net/http"
	"net/url"
	"os"
	"strings"
	"time"
)

const jobsURL = "https://paddleocr.aistudio-app.com/api/v2/ocr/jobs"

var ErrTemporary = errors.New("OCR 服务暂不可用")

type Paddle struct {
	jobs, token string
	client      *http.Client
}

func NewPaddle(token string) (*Paddle, error) {
	token = strings.TrimSpace(token)
	if token == "" {
		return nil, errors.New("请配置 PADDLEOCR_ACCESS_TOKEN")
	}
	return &Paddle{jobs: jobsURL, token: token, client: &http.Client{Timeout: 60 * time.Second}}, nil
}

type jobResponse struct {
	Code int `json:"code"`
	Data struct {
		ID     string `json:"jobId"`
		State  string `json:"state"`
		Result struct {
			JSON string `json:"jsonUrl"`
		} `json:"resultUrl"`
	} `json:"data"`
}

func (p *Paddle) Submit(ctx context.Context, path string, photo bool) (string, error) {
	file, err := os.Open(path)
	if err != nil {
		return "", err
	}
	defer file.Close()
	var body bytes.Buffer
	form := multipart.NewWriter(&body)
	if err := form.WriteField("model", "PaddleOCR-VL-1.8"); err != nil {
		return "", err
	}
	options, err := json.Marshal(map[string]any{
		"useDocOrientationClassify": photo, "useDocUnwarping": false, "useLayoutDeform": photo,
		"useLayoutDetection": true, "layoutShapeMode": "quad", "layoutUnclipRatio": 1.0,
		"returnMarkdownImages": false, "visualize": false,
	})
	if err != nil {
		return "", err
	}
	if err := form.WriteField("optionalPayload", string(options)); err != nil {
		return "", err
	}
	part, err := form.CreateFormFile("file", "page.png")
	if err != nil {
		return "", err
	}
	if _, err := io.Copy(part, file); err != nil {
		return "", err
	}
	if err := form.Close(); err != nil {
		return "", err
	}
	req, err := http.NewRequestWithContext(ctx, http.MethodPost, p.jobs, &body)
	if err != nil {
		return "", err
	}
	req.Header.Set("Content-Type", form.FormDataContentType())
	job, err := p.job(req)
	if err != nil {
		return "", err
	}
	if job.Data.ID == "" {
		return "", errors.New("OCR 未返回任务编号")
	}
	return job.Data.ID, nil
}

func (p *Paddle) Wait(ctx context.Context, id string, page int) (Result, error) {
	for {
		req, err := http.NewRequestWithContext(ctx, http.MethodGet, p.jobs+"/"+url.PathEscape(id), nil)
		if err != nil {
			return Result{}, err
		}
		job, err := p.job(req)
		if err != nil {
			return Result{}, err
		}
		switch job.Data.State {
		case "done":
			return p.download(ctx, job.Data.Result.JSON, page)
		case "pending", "running":
			select {
			case <-ctx.Done():
				return Result{}, ctx.Err()
			case <-time.After(2 * time.Second):
			}
		case "failed":
			return Result{}, errors.New("飞桨解析任务失败")
		default:
			return Result{}, errors.New("OCR 返回了未知的任务状态")
		}
	}
}

func (p *Paddle) job(req *http.Request) (jobResponse, error) {
	req.Header.Set("Authorization", "Bearer "+p.token)
	var job jobResponse
	if err := p.request(req, &job); err != nil {
		return job, err
	}
	if job.Code != 0 {
		return job, fmt.Errorf("飞桨任务错误码 %d", job.Code)
	}
	return job, nil
}

// Each job contains one PNG. The signed JSONL download must never receive the
// API credential, and its URL must not appear in errors or request logs.
func (p *Paddle) download(ctx context.Context, link string, page int) (Result, error) {
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, link, nil)
	if err != nil || req.URL.Scheme != "https" {
		return Result{}, errors.New("无效的 OCR 结果地址")
	}
	var record struct {
		Result struct {
			Pages []struct {
				Page pageResult `json:"prunedResult"`
			} `json:"layoutParsingResults"`
		} `json:"result"`
	}
	if err := p.request(req, &record); err != nil {
		return Result{}, err
	}
	if len(record.Result.Pages) != 1 {
		return Result{}, errors.New("OCR 返回的页数异常")
	}
	return record.Result.Pages[0].Page.normalize(page)
}

func (p *Paddle) request(req *http.Request, out any) error {
	resp, err := p.client.Do(req)
	if err != nil {
		var network *url.Error
		if errors.As(err, &network) {
			return fmt.Errorf("%w: %w", ErrTemporary, network.Err)
		}
		return err
	}
	defer resp.Body.Close()
	if resp.StatusCode >= 500 || resp.StatusCode == 408 || resp.StatusCode == 429 {
		return fmt.Errorf("%w: HTTP %d", ErrTemporary, resp.StatusCode)
	}
	if resp.StatusCode/100 != 2 {
		return fmt.Errorf("飞桨请求失败 HTTP %d", resp.StatusCode)
	}
	return json.NewDecoder(resp.Body).Decode(out)
}
