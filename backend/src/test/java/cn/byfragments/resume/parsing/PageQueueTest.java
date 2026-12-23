package cn.byfragments.resume.parsing;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;

import cn.byfragments.resume.SpringIT;
import cn.byfragments.resume.common.ApiError;
import cn.byfragments.resume.observability.Telemetry;
import cn.byfragments.resume.render.Asset;
import cn.byfragments.resume.render.Page;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.amqp.rabbit.listener.RabbitListenerEndpointRegistry;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

class PageQueueTest extends SpringIT {
    @Autowired RabbitListenerEndpointRegistry listeners;
    @Autowired OcrMapper pages;
    @Autowired StubOcr provider;

    @Autowired Telemetry telemetry;
    @Autowired OcrProperties config;

    @Test
    void publishesEveryPageBeforeWaitingAndMarksOnlyFailures() {
        var rabbit = mock(RabbitTemplate.class);
        var mapper = mock(OcrMapper.class);
        var events = mock(ApplicationEventPublisher.class);
        var batch = new PageQueue(mapper, renderer, provider, config, rabbit, events, telemetry);
        var sent = new ArrayList<CorrelationData>();
        doAnswer(invocation -> {
            sent.add(invocation.getArgument(2));
            if (sent.size() == 2) throw new IllegalStateException("send failed");
            if (sent.size() == 3) {
                sent.get(2).getFuture().complete(new CorrelationData.Confirm(false, "nack"));
                sent.get(0).getFuture().complete(new CorrelationData.Confirm(true, null));
            }
            return null;
        }).when(rabbit).send(eq("resume.pages"), any(Message.class), any(CorrelationData.class));
        assertEquals(503, assertThrows(ApiError.class, () -> batch.queuePages("v", 3)).status);
        verify(mapper).transition(new PageQueue.Job("v", 2, 0), "queued", "failed");
        verify(mapper).transition(new PageQueue.Job("v", 3, 0), "queued", "failed");
        verifyNoMoreInteractions(mapper);
        verify(events).publishEvent(new PageQueue.Changed("v"));
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class Fixture {
        @Bean @Primary
        StubOcr localProvider() { return new StubOcr(); }
    }

    static class StubOcr implements OcrProvider {
        final AtomicInteger submitted = new AtomicInteger();
        final AtomicInteger polls = new AtomicInteger();

        @Override
        public String submit(Path file, boolean photo, Instant deadline) {
            submitted.incrementAndGet();
            return "fixture";
        }

        @Override
        public Result await(String id, int page, Instant deadline) throws IOException {
            if (polls.incrementAndGet() == 1) throw new Temporary("OCR HTTP 503");
            throw new IOException("飞桨解析任务失败");
        }
    }

    @Test
    @EnabledIfEnvironmentVariable(named="TEST_AMQP_URL", matches=".+")
    void retriesExistingJobAfterTemporaryFailure() throws Exception {
        UUID owner = UUID.randomUUID();
        String id = owner.toString();
        jdbc.update("INSERT INTO users VALUES(?::uuid,?,'user',true,now())",id,id+"@example.test");
        Files.writeString(Files.createDirectory(root.resolve(id)).resolve("page-1.png"),"synthetic");
        var doc = store.create(owner, "测试", new Asset(id, "sample.pdf", List.of(new Page(1,100,200))));
        String version = doc.uploadedVersionId();
        var cookie = cookie(id);
        var stream = mvc.perform(get("/api/versions/{id}/ocr", version).cookie(cookie))
                .andExpect(request().asyncStarted()).andReturn();
        org.awaitility.Awaitility.await().until(() -> stream.getResponse().getContentAsString().contains("\"ocrStatus\":\"queued\""));
        var listener = listeners.getListenerContainer("ocrPages");
        listener.start();
        try {
            queue.queuePages(version, 1);
            stream.getAsyncResult(15000);
            assertTrue(stream.getResponse().getContentAsString().contains("\"ocrStatus\":\"failed\""));
            assertEquals("failed", pages.states(version).get(0).ocrStatus());
            assertEquals(1, provider.submitted.get());
            assertEquals(2, provider.polls.get());
            assertEquals("fixture",jdbc.queryForObject(
                    "SELECT ocr_job_id FROM resume_pages WHERE version_id=?::uuid",String.class, version));
            assertEquals(List.of(1), pages.retryFailed(version));
            var job = new PageQueue.Job(version, 1, 0);
            assertEquals("", pages.claim(job).ocrJobId());
            assertNull(pages.claim(job));
            pages.complete(job, "[]", 200, 100);
            assertEquals(List.of(new OcrMapper.State(1,200,100,"succeeded")), pages.states(version));
        } finally {
            listener.stop();
        }
    }
}
