package agent

import (
	"context"
	"encoding/json"
	"errors"
	"io"
	"log/slog"
	"net"
	"strconv"
	"strings"
	"time"

	"github.com/Fragmentaim/resume-review/internal/postgres"
	einoopenai "github.com/cloudwego/eino-ext/components/model/openai"
	"github.com/google/uuid"
	openaisdk "github.com/meguminnnnnnnnn/go-openai"
	"gorm.io/gorm"
)

type callError struct {
	code, reason string
	retry        bool
}

func (e *callError) Error() string         { return e.code + ": " + e.reason }
func (e *callError) PublicMessage() string { return e.reason }

func classify(err error) *callError {
	if errors.Is(err, context.DeadlineExceeded) {
		return &callError{"timeout", "模型请求超时，可以重试。", true}
	}
	if errors.Is(err, context.Canceled) {
		return &callError{"cancelled", "模型调用已中断。", false}
	}
	var api *einoopenai.APIError
	var request *openaisdk.RequestError
	code := 0
	if errors.As(err, &api) {
		code = api.HTTPStatusCode
	}
	if errors.As(err, &request) {
		code = request.HTTPStatusCode
	}
	switch code {
	case 400, 415, 422:
		return &callError{strconv.Itoa(code), "模型服务拒绝了本次请求的格式或输入。", false}
	case 401, 403:
		return &callError{strconv.Itoa(code), "模型服务认证失败或当前密钥缺少权限。", false}
	case 402:
		return &callError{"402", "模型服务额度不足。", false}
	case 408:
		return &callError{"408", "模型网关等待响应超时，可以重试。", true}
	case 404:
		return &callError{"404", "模型服务找不到当前模型或接口。", false}
	case 429:
		return &callError{"429", "模型服务限流或当前额度不足，可以稍后重试。", true}
	}
	if code >= 500 {
		return &callError{strconv.Itoa(code), "模型服务暂时不可用，可以稍后重试。", true}
	}
	var netError net.Error
	if errors.As(err, &netError) {
		return &callError{"network", "无法稳定连接模型服务，可以重试。", true}
	}
	// Provider-specific bodies can contain user input or credentials. Retain a bounded code and stable description only.
	message := strings.ToLower(err.Error())
	if strings.Contains(message, "empty response") || strings.Contains(message, "no choices") || strings.Contains(message, "empty choices") || errors.Is(err, io.EOF) || errors.Is(err, io.ErrUnexpectedEOF) {
		return &callError{"empty_response", "模型服务未返回可用结果，可以重试。", true}
	}
	var malformed *json.SyntaxError
	var unexpected *json.UnmarshalTypeError
	if errors.As(err, &malformed) || errors.As(err, &unexpected) {
		return &callError{"invalid_response", "模型服务返回了无法解析的响应，可以重试。", true}
	}
	return &callError{"model_error", "模型服务未能完成这次调用。", true}
}

func (e *Engine) startCall(ctx context.Context, runID, role string) (postgres.ModelCall, error) {
	row := postgres.ModelCall{ID: uuid.NewString(), RunID: runID, Agent: role, Model: e.modelID(role), Status: "running", Provider: e.provider, StartedAt: time.Now()}
	err := e.db.WithContext(ctx).Create(&row).Error
	return row, err
}

func (e *Engine) finishCall(row postgres.ModelCall, failure *callError) {
	ctx, cancel := context.WithTimeout(context.Background(), 4*time.Second)
	defer cancel()
	changes := map[string]any{"status": "succeeded", "latency_ms": time.Since(row.StartedAt).Milliseconds()}
	if failure != nil {
		changes["status"] = "failed"
		changes["error_code"] = failure.code
		changes["error_message"] = failure.reason
	}
	slog.Info("model_call", "run_id", row.RunID, "call_id", row.ID, "agent", row.Agent,
		"provider", row.Provider, "model", row.Model, "status", changes["status"],
		"latency_ms", changes["latency_ms"], "error_code", changes["error_code"])
	if err := e.db.WithContext(ctx).Model(&row).Updates(changes).Error; err != nil {
		slog.Error("保存模型调用状态", "id", row.ID, "error", err)
	}
}

func ListCalls(ctx context.Context, db *gorm.DB, role, status, query, runID string, offset, limit int) ([]postgres.ModelCall, int64, error) {
	calls := []postgres.ModelCall{}
	q := db.WithContext(ctx).Model(&postgres.ModelCall{})
	if role != "" {
		q = q.Where("agent = ?", role)
	}
	if status != "" {
		q = q.Where("status = ?", status)
	}
	if query != "" {
		q = q.Where("model ILIKE ?", "%"+query+"%")
	}
	if runID != "" {
		q = q.Where("run_id = ?", runID)
	}
	var total int64
	if err := q.Count(&total).Error; err != nil {
		return nil, 0, err
	}
	err := q.Order("started_at DESC, id DESC").Offset(offset).Limit(limit).Find(&calls).Error
	return calls, total, err
}
