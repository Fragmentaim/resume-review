package telemetry

import (
	"context"
	"time"

	"go.opentelemetry.io/otel"
	"go.opentelemetry.io/otel/attribute"
	"go.opentelemetry.io/otel/codes"
	"go.opentelemetry.io/otel/metric"
	"go.opentelemetry.io/otel/trace"
)

var (
	Tracer   = otel.Tracer("resume-review")
	meter    = otel.Meter("resume-review")
	duration = instrument(meter.Float64Histogram("operation.duration", metric.WithUnit("s"), metric.WithExplicitBucketBoundaries(.005, .02, .1, .5, 1, 2, 5, 10, 20, 40, 80, 160, 320)))
	first    = instrument(meter.Float64Histogram("llm.ttft", metric.WithUnit("s"), metric.WithExplicitBucketBoundaries(.05, .1, .25, .5, 1, 2, 5, 10, 30, 60)))
	tokens   = instrument(meter.Int64Counter("llm.tokens"))
)

// The OTel API returns a usable instrument even when reporting a configuration error.
func instrument[T any](value T, err error) T {
	if err != nil {
		otel.Handle(err)
	}
	return value
}

// IDs are span-only. Metric dimensions must have a bounded set of values.
func Finish(ctx context.Context, span trace.Span, start time.Time, op string, failed bool, labels ...attribute.KeyValue) {
	if failed {
		span.SetStatus(codes.Error, op)
	}
	span.End()
	duration.Record(ctx, time.Since(start).Seconds(), metric.WithAttributes(append(labels, attribute.String("operation", op), attribute.Bool("failed", failed))...))
}

func FirstToken(ctx context.Context, start time.Time, labels ...attribute.KeyValue) {
	seconds := time.Since(start).Seconds()
	trace.SpanFromContext(ctx).SetAttributes(attribute.Float64("llm.ttft", seconds))
	first.Record(ctx, seconds, metric.WithAttributes(labels...))
}

func Tokens(ctx context.Context, kind string, count int, labels ...attribute.KeyValue) {
	trace.SpanFromContext(ctx).SetAttributes(attribute.Int("llm.tokens."+kind, count))
	tokens.Add(ctx, int64(count), metric.WithAttributes(append(labels, attribute.String("type", kind))...))
}

var runtimeEvents = instrument(meter.Int64Counter("agent.runtime.events"))

func RuntimeEvent(ctx context.Context, role, kind string, failed bool) {
	runtimeEvents.Add(ctx, 1, metric.WithAttributes(attribute.String("agent", role), attribute.String("event", kind), attribute.Bool("failed", failed)))
}
