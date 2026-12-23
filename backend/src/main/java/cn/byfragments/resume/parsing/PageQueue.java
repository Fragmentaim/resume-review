package cn.byfragments.resume.parsing;
import cn.byfragments.resume.common.Api;
import cn.byfragments.resume.common.ApiError;
import cn.byfragments.resume.observability.Telemetry;
import cn.byfragments.resume.render.Renderer;

import jakarta.annotation.PostConstruct;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import org.springframework.amqp.core.Declarables;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.boot.sql.init.dependency.DependsOnDatabaseInitialization;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;

@Service
@DependsOnDatabaseInitialization
@Slf4j
@RequiredArgsConstructor
public final class PageQueue {
    private static final String PAGES = "resume.pages";
    private static final String[] ROUTES = {PAGES, "resume.retry.5s", "resume.retry.30s"};
    record Job(String versionId, int pageNo, int attempt) {}
    public record Changed(String versionId) {}

    private final OcrMapper pages;
    private final Renderer renderer;
    private final OcrProvider provider;
    private final OcrProperties ocr;
    private final RabbitTemplate rabbit;
    private final ApplicationEventPublisher events;
    private final Telemetry telemetry;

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
        publish(id, IntStream.rangeClosed(1, count).boxed().toList());
    }

    void retryFailed(String id) {
        publish(id, pages.retryFailed(id));
    }

    private void publish(String id, List<Integer> numbers) {
        var pending = new LinkedHashMap<Job, CompletableFuture<Void>>();
        for (int page : numbers) {
            var job = new Job(id, page, 0);
            pending.put(job, send(job));
        }
        boolean failed = false;
        for (var entry : pending.entrySet()) {
            try {
                entry.getValue().join();
            } catch (RuntimeException error) {
                pages.transition(entry.getKey(), "queued", "failed");
                log.error("OCR 投递失败 {}", entry.getKey(), error);
                failed = true;
            }
        }
        if (failed) {
            events.publishEvent(new Changed(id));
            throw new ApiError(503, "ocr_queue", "版本已保存，解析投递失败，请刷新后重试解析。");
        }
    }

    private CompletableFuture<Void> send(Job job) {
        String route = ROUTES[job.attempt];
        var props = new MessageProperties();
        return telemetry.publish(route, props.getHeaders(), () -> {
            var message = new Message(Api.JSON.writeValueAsBytes(job), props);
            var confirmation = new CorrelationData();
            rabbit.send(route, message, confirmation);
            return confirmation.getFuture().thenAccept(ack -> {
                if (!ack.isAck() || confirmation.getReturned() != null)
                    throw new IllegalStateException("RabbitMQ 未确认投递");
            }).orTimeout(5, TimeUnit.SECONDS);
        });
    }

    @RabbitListener(id = "ocrPages", queues = PAGES)
    public void consume(Message message) throws Exception {
        var job = Api.JSON.readValue(message.getBody(), Job.class);
        var task = pages.claim(job);
        if (task == null) return;
        String state = "processing";
        try (var attempt = telemetry.ocr(message.getMessageProperties().getHeaders(),
                job.versionId, job.pageNo, job.attempt + 1)) {
            try {
                parse(job, task);
                attempt.success();
            } catch (OcrProvider.Temporary error) {
                if (job.attempt + 1 >= ROUTES.length) throw error;
                pages.transition(job, "processing", "queued");
                state = "queued";
                send(new Job(job.versionId, job.pageNo, job.attempt + 1)).join();
            }
        } catch (Exception error) {
            pages.transition(job, state, "failed");
            throw error;
        } finally {
            events.publishEvent(new Changed(job.versionId));
        }
    }

    private void parse(Job job, OcrMapper.Task task) throws Exception {
        Instant deadline = Instant.now().plus(ocr.attemptTimeout());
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
