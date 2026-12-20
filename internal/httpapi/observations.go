package httpapi

import (
	"fmt"
	"log/slog"
	"net/http"

	"github.com/Fragmentaim/resume-review/internal/postgres"
	"go.opentelemetry.io/otel/trace"
)

func (s *Server) observations(w http.ResponseWriter, r *http.Request, _ postgres.User) {
	if s.archive == nil {
		replyError(w, 503, "not_configured", "尚未配置 SLS 观测数据源")
		return
	}
	var result any
	var err error
	if id := r.PathValue("runId"); id != "" {
		run, ok := idParam(w, id)
		if !ok {
			return
		}
		span, e := trace.SpanIDFromHex(r.PathValue("callId"))
		if e != nil {
			replyError(w, 400, "invalid_span", "调用 ID 无效")
			return
		}
		result, err = s.archive.Body(run, span.String())
	} else {
		result, err = s.archive.Recent()
	}
	if err != nil {
		slog.Error("观测查询失败", "type", fmt.Sprintf("%T", err), "run", r.PathValue("runId"))
		replyError(w, 502, "archive_unavailable", "日志尚未就绪或查询失败，请稍后重试")
		return
	}
	jsonReply(w, 200, result)
}
