package cn.byfragments.resume.parsing;
import cn.byfragments.resume.common.Api;
import cn.byfragments.resume.common.ApiError;
import cn.byfragments.resume.render.Renderer;

import io.opentelemetry.api.GlobalOpenTelemetry;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.metrics.DoubleHistogram;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.propagation.TextMapGetter;

import jakarta.annotation.PostConstruct;

import org.springframework.amqp.core.Declarables;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.boot.sql.init.dependency.DependsOnDatabaseInitialization;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;

@Service
@DependsOnDatabaseInitialization
public final class PageQueue {
    private static final String PAGES = "resume.pages";
    private static final String[] ROUTES = {PAGES, "resume.retry.5s", "resume.retry.30s"};
    private static final TextMapGetter<Map<String, Object>> HEADERS = new TextMapGetter<>() {
        public Iterable<String> keys(Map<String, Object> headers) { return headers.keySet(); }
        public String get(Map<String, Object> headers, String key) {
            return headers.get(key) == null ? null : headers.get(key).toString();
        }
    };

    record Job(String versionId, int pageNo, int attempt) {}
    record Changed(String versionId) {}

    private final OcrMapper pages;
    private final Renderer renderer;
    private final OcrProvider provider;
    private final RabbitTemplate rabbit;
    private final ApplicationEventPublisher events;
    private final DoubleHistogram duration = GlobalOpenTelemetry.getMeter("resume-review")
            .histogramBuilder("operation.duration").setUnit("s").build();

    PageQueue(OcrMapper pages, Renderer renderer, OcrProvider provider, RabbitTemplate rabbit, ApplicationEventPublisher events) {
        this.pages = pages;
        this.renderer = renderer;
        this.provider = provider;
        this.rabbit = rabbit;
        this.events = events;
    }

    @Bean
    static Declarables ocrQueues() {
        return new Declarables(
                QueueBuilder.durable("resume.dead").build(),
                QueueBuilder.durable(PAGES).deadLetterExchange("").deadLetterRoutingKey("resume.dead").build(),
                QueueBuilder.durable(ROUTES[1]).ttl(5000).deadLetterExchange("").deadLetterRoutingKey(PAGES).build(),
                QueueBuilder.durable(ROUTES[2]).ttl(30000).deadLetterExchange("").deadLetterRoutingKey(PAGES).build());
    }

    @PostConstruct
    void recover() {
        pages.recover();
    }

    public void queuePages(String id, int count) {
        enqueue(id, IntStream.rangeClosed(1, count).boxed().toList());
    }

    void retryFailed(String id) {
        enqueue(id, pages.retryFailed(id));
    }

    private void enqueue(String id, List<Integer> numbers) {
        Exception failed = null;
        for (int page : numbers) {
            try {
                publish(new Job(id, page, 0));
            } catch (Exception error) {
                if (failed == null) failed = error;
                else failed.addSuppressed(error);
            }
        }
        if (failed != null) {
            events.publishEvent(new Changed(id));
            System.getLogger(PageQueue.class.getName()).log(System.Logger.Level.ERROR, "OCR 投递失败 " + id, failed);
            throw new ApiError(503, "ocr_queue", "版本已保存，解析投递失败，请刷新后重试解析。");
        }
    }

    private void publish(Job job) throws Exception {
        long start = System.nanoTime();
        String route = ROUTES[job.attempt];
        var span = GlobalOpenTelemetry.getTracer("resume-review").spanBuilder(route + " publish")
                .setSpanKind(SpanKind.PRODUCER).startSpan();
        boolean failed = false;
        try (var scope = span.makeCurrent()) {
            Message message = new Message(Api.JSON.writeValueAsBytes(job));
            GlobalOpenTelemetry.getPropagators().getTextMapPropagator()
                    .inject(Context.current(), message.getMessageProperties().getHeaders(), Map::put);
            var confirmation = new CorrelationData();
            rabbit.send(route, message, confirmation);
            if (!confirmation.getFuture().get(5, TimeUnit.SECONDS).isAck() || confirmation.getReturned() != null)
                throw new IOException("RabbitMQ 未确认投递");
        } catch (Exception error) {
            failed = true;
            span.setStatus(StatusCode.ERROR);
            pages.transition(job, "queued", "failed");
            throw error;
        } finally {
            duration.record((System.nanoTime() - start) / 1e9, Attributes.builder()
                    .put("operation", "queue.publish").put("queue", route).put("failed", failed).build());
            span.end();
        }
    }

    @RabbitListener(id = "ocrPages", queues = PAGES)
    public void consume(Message message) throws Exception {
        var job = Api.JSON.readValue(message.getBody(), Job.class);
        var task = pages.claim(job);
        if (task == null) return;
        var parent = GlobalOpenTelemetry.getPropagators().getTextMapPropagator()
                .extract(Context.root(), message.getMessageProperties().getHeaders(), HEADERS);
        var span = GlobalOpenTelemetry.getTracer("resume-review").spanBuilder("ocr.page")
                .setParent(parent).setSpanKind(SpanKind.CONSUMER).setAttribute("version.id", job.versionId)
                .setAttribute("page", job.pageNo).setAttribute("attempt", job.attempt + 1).startSpan();
        long start = System.nanoTime();
        boolean failed = true;
        try (var scope = span.makeCurrent()) {
            try {
                parse(job, task);
                failed = false;
            } catch (OcrProvider.Temporary temporary) {
                if (job.attempt + 1 >= ROUTES.length) throw temporary;
                pages.transition(job, "processing", "queued");
                publish(new Job(job.versionId, job.pageNo, job.attempt + 1));
            }
        } catch (Exception error) {
            pages.transition(job, "processing", "failed");
            throw error;
        } finally {
            if (failed) span.setStatus(StatusCode.ERROR);
            duration.record((System.nanoTime() - start) / 1e9, Attributes.builder()
                    .put("operation", "ocr.page").put("failed", failed).build());
            span.end();
            events.publishEvent(new Changed(job.versionId));
        }
    }

    private void parse(Job job, OcrMapper.Task task) throws Exception {
        Instant deadline = Instant.now().plusSeconds(300);
        var path = renderer.path(task.storageKey()).resolve("page-" + job.pageNo + ".png");
        String remoteId = task.ocrJobId();
        if (remoteId == null || remoteId.isEmpty()) {
            remoteId = provider.submit(path, Renderer.isPhoto(task.originalName()), deadline);
            pages.submitted(job, remoteId);
        }
        var result = provider.await(remoteId, job.pageNo, deadline);
        if (result.angle() != 0) Renderer.rotatePhoto(path, result.angle());
        boolean swap = result.angle() == 90 || result.angle() == 270;
        pages.complete(job, Api.JSON.writeValueAsString(result.blocks()),
                swap ? task.height() : task.width(), swap ? task.width() : task.height());
    }
}
