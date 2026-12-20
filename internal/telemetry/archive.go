package telemetry

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"log/slog"
	"os"
	"strconv"
	"strings"
	"time"

	sls "github.com/aliyun/aliyun-log-go-sdk"
	"github.com/aliyun/aliyun-log-go-sdk/producer"
	"go.opentelemetry.io/otel/trace"
)

// Only an explicit archive logger can send model data. Application logs keep
// their default handler and never receive request or response bodies.
type Archive struct {
	project, store, traces string
	client                 sls.ClientInterface
	sender                 *producer.Producer
	log                    *slog.Logger
}

func OpenArchive() (*Archive, error) {
	endpoint := os.Getenv("SLS_ENDPOINT")
	if endpoint == "" {
		return nil, nil
	}
	a := &Archive{traces: os.Getenv("SLS_TRACE_PROJECT"), project: os.Getenv("SLS_PROJECT"), store: os.Getenv("SLS_LOGSTORE")}
	id, secret := os.Getenv("SLS_ACCESS_KEY_ID"), os.Getenv("SLS_ACCESS_KEY_SECRET")
	if os.Getenv("OTEL_EXPORTER_OTLP_TRACES_ENDPOINT") == "" && os.Getenv("OTEL_EXPORTER_OTLP_ENDPOINT") == "" {
		return nil, errors.New("SLS dashboard requires an OTLP trace endpoint")
	}
	if a.traces == "" || id == "" || secret == "" || a.store == "" || a.project == "" {
		return nil, errors.New("incomplete SLS configuration")
	}
	creds := sls.NewStaticCredentialsProvider(id, secret, "")
	cfg := producer.GetDefaultProducerConfig()
	cfg.CredentialsProvider = creds
	cfg.Endpoint = endpoint
	cfg.MaxBlockSec = 0
	cfg.TotalSizeLnBytes = 16 << 20
	cfg.MaxIoWorkerCount = 2
	cfg.AllowLogLevel = "error"
	cfg.DisableRuntimeMetrics = true
	sender, err := producer.NewProducer(cfg)
	if err != nil {
		return nil, err
	}
	a.sender = sender
	a.client = sls.CreateNormalInterfaceV2(endpoint, creds)
	a.log = slog.New(slog.NewJSONHandler(a, nil))
	sender.Start()
	return a, nil
}

func (a *Archive) Close() error { return errors.Join(a.sender.Close(5000), a.client.Close()) }

// Write implements the sink for the dedicated JSON handler. Keep identifiers
// searchable, and split large UTF-8 payloads below the producer batch limit.
func (a *Archive) Write(data []byte) (int, error) {
	var event struct {
		Msg, Run, Trace, Span string
		Payload               json.RawMessage
	}
	if err := json.Unmarshal(data, &event); err != nil {
		return 0, err
	}
	body := string(event.Payload)
	const limit = 192 << 10
	parts := []string{}
	for len(body) > limit {
		n := limit
		for body[n]&0xc0 == 0x80 {
			n--
		}
		parts = append(parts, body[:n])
		body = body[n:]
	}
	parts = append(parts, body)
	for i, part := range parts {
		row := producer.GenerateLog(uint32(time.Now().Unix()), map[string]string{"service": "resume-review", "msg": event.Msg, "run_id": event.Run, "call_id": event.Span, "trace_id": event.Trace, "span_id": event.Span, "part": strconv.Itoa(i), "parts": strconv.Itoa(len(parts)), "payload": part})
		if err := a.sender.SendLog(a.project, a.store, "", "", row); err != nil {
			slog.Error("SLS enqueue failed", "error", err)
			return 0, err
		}
	}
	return len(data), nil
}

func (a *Archive) Body(run, call string) (json.RawMessage, error) {
	now := time.Now()
	query := fmt.Sprintf(`msg:rrdetail and run_id:"%s" and call_id:"%s"`, run, call)
	res, err := a.client.GetLogs(a.project, a.store, "", now.Add(-7*24*time.Hour).Unix(), now.Unix()+1, query, 100, 0, false)
	if err != nil {
		return nil, err
	}
	parts := map[int]string{}
	total := 0
	for _, item := range res.Logs {
		if item["run_id"] != run || item["call_id"] != call {
			continue
		}
		n, err := strconv.Atoi(item["part"])
		if err != nil {
			return nil, err
		}
		total, err = strconv.Atoi(item["parts"])
		if err != nil {
			return nil, err
		}
		parts[n] = item["payload"]
	}
	if res.Progress != "Complete" || total == 0 || total != len(parts) {
		return nil, errors.New("incomplete SLS record")
	}
	var b strings.Builder
	for i := range total {
		b.WriteString(parts[i])
	}
	raw := json.RawMessage(b.String())
	if !json.Valid(raw) {
		return nil, errors.New("invalid SLS record")
	}
	return raw, nil
}

type runKey struct{}

func (a *Archive) Bind(ctx context.Context, run string) context.Context {
	if a == nil {
		return ctx
	}
	sc := trace.SpanContextFromContext(ctx)
	return context.WithValue(ctx, runKey{}, a.log.With("run", run, "trace", sc.TraceID().String()))
}
func Recording(ctx context.Context) bool { return ctx.Value(runKey{}) != nil }
func Record(ctx context.Context, body any) {
	logger := ctx.Value(runKey{}).(*slog.Logger)
	span := trace.SpanContextFromContext(ctx).SpanID().String()
	logger.Info("rrdetail", "span", span, "payload", body)
}
