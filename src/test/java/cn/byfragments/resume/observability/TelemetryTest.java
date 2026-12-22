package cn.byfragments.resume.observability;

import io.opentelemetry.api.trace.Span;
import io.opentelemetry.instrumentation.spring.autoconfigure.OpenTelemetryAutoConfiguration;
import io.opentelemetry.sdk.autoconfigure.spi.ConfigProperties;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import java.util.HashMap;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class TelemetryTest {
    private final ApplicationContextRunner app = new ApplicationContextRunner()
            .withInitializer(new ConfigDataApplicationContextInitializer())
            .withPropertyValues("otel.exporter.otlp.endpoint=", "otel.exporter.otlp.traces.endpoint=",
                    "otel.exporter.otlp.metrics.endpoint=")
            .withUserConfiguration(OpenTelemetryAutoConfiguration.class, Telemetry.class);

    @Test void noImplicitLocalCollector() {
        app.run(context -> {
            var config = context.getBean(ConfigProperties.class);
            for (String signal : List.of("traces", "metrics", "logs"))
                assertEquals(List.of("none"), config.getList("otel." + signal + ".exporter"), signal);
        });
    }

    @Test void traceOnlyDoesNotEnableMetrics() {
        app.withPropertyValues("otel.exporter.otlp.traces.endpoint=http://127.0.0.1:4318/v1/traces")
                .run(context -> {
                    var config = context.getBean(ConfigProperties.class);
                    assertEquals(List.of("none"), config.getList("otel.metrics.exporter"));
                    assertEquals(List.of("otlp"), config.getList("otel.traces.exporter"));
                });
    }

    @Test void publishSpansStayOpenUntilConfirmationAndOcrContinuesTheTrace() {
        app.run(context -> {
            var telemetry = context.getBean(Telemetry.class);
            var headers = new HashMap<String, Object>();
            var confirmation = new CompletableFuture<Void>();
            var producer = new AtomicReference<Span>();
            var sent = telemetry.publish("resume.pages", headers, () -> {
                producer.set(Span.current());
                return confirmation;
            });

            assertTrue(producer.get().isRecording());
            confirmation.complete(null);
            sent.join();
            assertFalse(producer.get().isRecording());
            try (var attempt = telemetry.ocr(headers, "version", 1, 1)) {
                assertEquals(producer.get().getSpanContext().getTraceId(),
                        Span.current().getSpanContext().getTraceId());
                attempt.success();
            }
        });
    }
}
