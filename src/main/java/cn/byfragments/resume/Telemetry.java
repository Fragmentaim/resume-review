package cn.byfragments.resume;

import static cn.byfragments.resume.Api.env;

import com.fasterxml.jackson.databind.JsonNode;

import io.javalin.Javalin;
import io.opentelemetry.api.GlobalOpenTelemetry;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.metrics.Meter;
import io.opentelemetry.api.trace.*;
import io.opentelemetry.sdk.autoconfigure.AutoConfiguredOpenTelemetrySdk;

import jakarta.servlet.http.HttpServletResponse;

import java.util.*;
import java.util.concurrent.Callable;

final class Telemetry implements AutoCloseable {
    private final ModelProxy model = new ModelProxy();
    private final Archive archive = env("SLS_ENDPOINT", "").isEmpty() ? null : new Archive();
    private final Tracer tracer;
    private final Meter meter;

    static void setup() {

        AutoConfiguredOpenTelemetrySdk.builder().setResultAsGlobal()
            .addPropertiesSupplier(() -> Map.of("otel.service.name","resume-review",
                "otel.exporter.otlp.protocol","http/protobuf", "otel.logs.exporter","none",
                "otel.metric.export.interval","30000", "otel.traces.exporter", exporter("TRACES"),
                "otel.metrics.exporter",exporter("METRICS"))).build();
    }

    private static String exporter(String type) {
        return env("OTEL_EXPORTER_OTLP_" + type + "_ENDPOINT",env("OTEL_EXPORTER_OTLP_ENDPOINT","")).isBlank()
            ? "none" : "otlp";
    }

    Telemetry() {
        tracer = GlobalOpenTelemetry.getTracer("resume-review");
        meter = GlobalOpenTelemetry.getMeter("resume-review");
    }

    void routes(Javalin app) {
        model.validate();
        String path = "/api/admin/observations";
        app.get(path, ctx -> Archive.query(ctx, archive, false));
        app.get(path + "/{runId}/{callId}", ctx -> Archive.query(ctx, archive, true));
    }

    private final class Call implements AutoCloseable {
        final String id = UUID.randomUUID().toString();
        final Span span;
        final long start = System.nanoTime();
        boolean failed = true;
        Call(String version, String role, String name) {
            span = tracer.spanBuilder(name).setAttribute("version.id",version).setAttribute("run.id",id)
                .setAttribute("agent",role).startSpan();
        }
        void record(Object input, Object output, int status) {
            if (archive != null) archive.record(id,span.getSpanContext(),status == 0
                ? Map.of("input",input,"output",output)
                : Map.of("input",input,"output",output,"status",status));
        }
        void finish(String operation, String key, String value) {
            meter.histogramBuilder("operation.duration").setUnit("s").build().record(
                (System.nanoTime()-start)/1e9, Attributes.builder().put("operation",operation)
                    .put(key,value).put("failed",failed).build());
        }
        public void close() {
            if (failed) span.setStatus(StatusCode.ERROR);
            span.end();
        }
    }

    JsonNode tool(String version, String role, String name, JsonNode args, Callable<JsonNode> invoke) throws Exception {
        try (var call = new Call(version,role,"tool."+name)) {
            try {
                JsonNode result = invoke.call();
                call.failed = false;
                if (archive != null) {
                    var texts = new ArrayList<String>();
                    for (var item : result) if (item.has("text")) texts.add(item.get("text").asText());
                    call.record(args,texts,0);
                }
                return result;
            } finally { call.finish("tool","tool",name); }
        }
    }

    void proxy(String version, String role, String path, byte[] body, HttpServletResponse response) throws Exception {
        if (path.endsWith("/count_tokens")) {
            model.forward(path,body,response,null);
            return;
        }
        var req = Api.JSON.readTree(body);
        try (var call = new Call(version,role,"llm.chat")) {
            call.span.setAttribute("model",req.path("model").asText());
            var usage = new ModelProxy.Usage(call.span,meter,role,call.start);
            try {
                model.forward(path,body,response,usage);
                call.failed = response.getStatus()!=200;
                usage.finish();
                if (archive != null) call.record(ModelProxy.prompt(req),usage.text.toString(),response.getStatus());
            } finally { call.finish("llm.chat","agent",role); }
        }
    }

    void runtime(String version, String role, JsonNode event) {
        String kind = event.path("hook_event_name").asText();
        String reason = event.path("reason").asText();
        boolean failed = switch (kind) {
            case "SessionStart","SessionEnd" -> false;
            case "PreToolUse","PostToolUse" -> !reason.isEmpty();
            case "PostToolUseFailure" -> true;
            case "ProcessExit" -> reason.equals("missing_session_end");
            case "ActorStop" -> event.hasNonNull("exit_code") ? event.get("exit_code").asInt()!=0 : reason.equals("process_exit");
            default -> throw new ApiError(400,"invalid_event","无效事件");
        };
        org.slf4j.LoggerFactory.getLogger(Telemetry.class).info("agent.runtime version={} role={} kind={} failed={} pid={} reason={}", version, role, kind, failed, event.path("pid").asLong(),reason);
        try (var call = new Call(version,role,"runtime."+kind)) {
            call.failed = failed;
            call.span.setAttribute("process.pid",event.path("pid").asLong())
                .setAttribute("session.id",event.path("session_id").asText())
                .setAttribute("tool.id",event.path("tool_use_id").asText())
                .setAttribute("tool",event.path("tool_name").asText()).setAttribute("reason",reason);
            call.record(Map.of("version",version,"role",role),event,0);
            meter.counterBuilder("agent.runtime.events").build().add(1,Attributes.builder()
                .put("agent",role).put("event",kind).put("failed",failed).build());
        }
    }

    public void close() throws Exception {
        if (archive != null) archive.close();
    }
}
