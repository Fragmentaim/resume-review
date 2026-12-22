package cn.byfragments.resume.observability;
import cn.byfragments.resume.common.ApiError;

import com.fasterxml.jackson.databind.JsonNode;

import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import io.modelcontextprotocol.spec.McpSchema.TextContent;
import io.opentelemetry.api.GlobalOpenTelemetry;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.metrics.LongCounter;
import io.opentelemetry.api.metrics.DoubleHistogram;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.Scope;
import io.opentelemetry.context.propagation.TextMapGetter;
import io.opentelemetry.api.trace.*;
import io.opentelemetry.sdk.autoconfigure.AutoConfiguredOpenTelemetrySdk;


import lombok.extern.slf4j.Slf4j;

import org.springframework.stereotype.Service;

import java.util.*;
import java.util.concurrent.Callable;
import java.util.function.Supplier;
import java.util.concurrent.CompletableFuture;

@Service
@Slf4j
public final class Telemetry {
    private static final TextMapGetter<Map<String, Object>> HEADERS = new TextMapGetter<>() {
        public Iterable<String> keys(Map<String, Object> headers) { return headers.keySet(); }
        public String get(Map<String, Object> headers, String key) {
            return Objects.toString(headers.get(key), null);
        }
    };

    private final DoubleHistogram duration;
    private final SlsArchive archive;
    private final Tracer tracer;
    private final LongCounter runtimeEvents;

    public static void setup() {

        AutoConfiguredOpenTelemetrySdk.builder().setResultAsGlobal()
            .addPropertiesSupplier(() -> Map.of("otel.service.name","resume-review",
                "otel.exporter.otlp.protocol","http/protobuf", "otel.logs.exporter","none",
                "otel.metric.export.interval","30000", "otel.traces.exporter", exporter("TRACES"),
                "otel.metrics.exporter",exporter("METRICS"))).build();
    }

    private static String exporter(String type) {
        return System.getenv().getOrDefault("OTEL_EXPORTER_OTLP_" + type + "_ENDPOINT",
                System.getenv().getOrDefault("OTEL_EXPORTER_OTLP_ENDPOINT","")).isBlank()
            ? "none" : "otlp";
    }

    Telemetry(Optional<SlsArchive> archive) {
        this.archive = archive.orElse(null);
        tracer = GlobalOpenTelemetry.getTracer("resume-review");
        var meter = GlobalOpenTelemetry.getMeter("resume-review");
        runtimeEvents = meter.counterBuilder("agent.runtime.events").build();
        duration = meter.histogramBuilder("operation.duration").setUnit("s").build();
    }

    private void elapsed(long start, Attributes tags, boolean failed) {
        duration.record((System.nanoTime() - start) / 1e9, tags.toBuilder().put("failed", failed).build());
    }

    public Call start(String name) {
        return new Call(tracer.spanBuilder(name), name);
    }

    public Call ocr(Map<String, Object> headers, String version, int page, int attempt) {
        var parent = GlobalOpenTelemetry.getPropagators().getTextMapPropagator().extract(Context.root(), headers, HEADERS);
        return new Call(tracer.spanBuilder("ocr.page").setParent(parent).setSpanKind(SpanKind.CONSUMER)
                .setAttribute("version.id", version).setAttribute("page", page).setAttribute("attempt", attempt), "ocr.page");
    }

    public CompletableFuture<Void> publish(String route, Map<String, Object> headers, Callable<CompletableFuture<Void>> send) {
        var span = tracer.spanBuilder(route + " publish").setSpanKind(SpanKind.PRODUCER).startSpan();
        long start = System.nanoTime();
        CompletableFuture<Void> result;
        try (var scope = span.makeCurrent()) {
            GlobalOpenTelemetry.getPropagators().getTextMapPropagator().inject(Context.current(), headers, Map::put);
            result = send.call();
        } catch (Exception error) {
            result = CompletableFuture.failedFuture(error);
        }
        return result.whenComplete((ignored, error) -> {
            if (error != null) span.setStatus(StatusCode.ERROR);
            span.end();
            elapsed(start, Attributes.builder().put("operation", "queue.publish").put("queue", route).build(), error != null);
        });
    }

    public final class Call implements AutoCloseable {
        private final long start = System.nanoTime();
        private final Span span;
        private final Scope scope;
        private final Attributes tags;
        private final String id;
        private boolean failed = true;

        private Call(SpanBuilder builder, String operation) {
            this(builder, null, Attributes.builder().put("operation", operation).build());
        }

        private Call(SpanBuilder builder, String id, Attributes tags) {
            this.id = id;
            this.tags = tags;
            span = builder.startSpan();
            scope = span.makeCurrent();
        }

        public void version(String version) { span.setAttribute("version.id", version); }
        public void success() { failed = false; }

        private void record(Object input, Object output) {
            if (archive != null) archive.record(id, span.getSpanContext(), Map.of("input", input, "output", output));
        }

        public void close() {
            scope.close();
            if (failed) span.setStatus(StatusCode.ERROR);
            span.end();
            if (tags != null) elapsed(start, tags, failed);
        }
    }

    private Call agent(String version, String role, String name, Attributes tags) {
        String id = UUID.randomUUID().toString();
        return new Call(tracer.spanBuilder(name).setAttribute("version.id", version)
                .setAttribute("run.id", id).setAttribute("agent", role), id, tags);
    }

    public CallToolResult tool(String version, String role, String name, Map<String, ?> args, Supplier<CallToolResult> invoke) {
        var tags = Attributes.builder().put("operation", "tool").put("tool", name).build();
        try (var call = agent(version, role, "tool." + name, tags)) {
            var result = invoke.get();
            call.success();
            if (archive != null) {
                var texts = new ArrayList<String>();
                for (var item : result.content()) if (item instanceof TextContent text) texts.add(text.text());
                call.record(args, texts);
            }
            return result;
        }
    }

    void applicationError(String logger, String message, Object details) {
        try (var call = agent("", "server", "application." + message, null)) {
            call.span.setAttribute("error.type", logger);
            call.record(Map.of("来源", logger, "事件", message), details);
        }
    }

    public void runtime(String version, String role, JsonNode event) {
        String kind = event.path("hook_event_name").asText();
        String reason = event.path("reason").asText();
        boolean failed = switch (kind) {
            case "SessionStart","SessionEnd" -> false;
            case "PreToolUse" -> true;
            case "ProcessExit" -> reason.equals("missing_session_end");
            case "ActorStop" -> event.hasNonNull("exit_code") ? event.get("exit_code").asInt()!=0 : reason.equals("process_exit");
            default -> throw new ApiError(400,"invalid_event","无效事件");
        };
        log.info("agent.runtime version={} role={} kind={} failed={} pid={} reason={}", version, role, kind, failed, event.path("pid").asLong(),reason);
        try (var call = agent(version, role, "runtime." + kind, null)) {
            call.failed = failed;
            call.span.setAttribute("process.pid",event.path("pid").asLong())
                .setAttribute("session.id",event.path("session_id").asText())
                .setAttribute("tool.id",event.path("tool_use_id").asText())
                .setAttribute("tool",event.path("tool_name").asText()).setAttribute("reason",reason);
            call.record(Map.of("version",version,"role",role),event);
            runtimeEvents.add(1,Attributes.builder()
                .put("agent",role).put("event",kind).put("failed",failed).build());
        }
    }
}
