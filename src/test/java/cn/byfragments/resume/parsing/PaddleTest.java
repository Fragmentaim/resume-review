package cn.byfragments.resume.parsing;

import static org.junit.jupiter.api.Assertions.*;

import cn.byfragments.resume.common.Api;

import com.sun.net.httpserver.HttpServer;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

class PaddleTest {
    private PaddleOcrProvider provider(HttpServer server) {
        var url = "http://127.0.0.1:" + server.getAddress().getPort() + "/jobs";
        return new PaddleOcrProvider(new OcrProperties(url, "test-model", "fixture",
                Duration.ofSeconds(5), Duration.ofSeconds(2), Duration.ofMillis(5)));
    }

    @Test void coordinatesAndReferences() throws IOException {
        var raw = Api.JSON.readTree("""
            {"width":300,"height":100,"doc_preprocessor_res":{"angle":90},"parsing_res_list":[
              {"block_content":" "},
              {"block_label":"title","block_content":" 简历 ","block_order":null,
               "block_quad":[[-1,0],[300,0],[305,101],[100,80]]}]}
            """);
        var result = PaddleOcrProvider.normalize(raw, 3);
        assertEquals(90, result.angle());
        assertEquals(1, result.blocks().size());
        var block = result.blocks().get(0);
        assertEquals("P3-B02", block.id());
        assertNull(block.order());
        assertEquals("简历",block.text());
        assertArrayEquals(new double[]{0,0},block.quad()[0]);
        assertArrayEquals(new double[]{1,1},block.quad()[2]);
        assertArrayEquals(new double[]{.333333,.8},block.quad()[3]);
        assertThrows(IOException.class, () -> PaddleOcrProvider.normalize(raw.path("bad"),1));
    }

    @Test void submitsAndPollsUntilFailure(@TempDir Path dir) throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var polls = new AtomicInteger();
        server.createContext("/jobs", exchange -> {
            try (exchange) {
                exchange.getRequestBody().readAllBytes();
                String data = switch (exchange.getRequestMethod() + " " + exchange.getRequestURI()) {
                    case "POST /jobs" -> "{\"jobId\":\"job 1\"}";
                    case "GET /jobs/job%201" -> polls.incrementAndGet() == 1
                            ? "{\"state\":\"running\"}" : "{\"state\":\"failed\"}";
                    default -> "{}";
                };
                var body = ("{\"code\":0,\"data\":" + data + "}").getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
            }
        });
        var paddle = provider(server);
        server.start();
        try {
            var deadline = Instant.now().plusSeconds(5);
            var id = paddle.submit(Files.writeString(dir.resolve("page.png"), "image"), false, deadline);
            assertEquals("job 1", id);
            var failure = assertThrowsExactly(IOException.class, () -> paddle.await(id, 1, deadline));
            assertEquals("飞桨解析任务失败", failure.getMessage());
            assertEquals(2, polls.get());
            assertThrows(OcrProvider.Temporary.class, () -> paddle.await(id, 1, Instant.EPOCH));
            assertEquals(2, polls.get());
        } finally {
            server.stop(0);
        }
        var network = assertThrows(OcrProvider.Temporary.class, () -> paddle.await("job", 1, Instant.now().plusSeconds(3)));
        assertInstanceOf(org.springframework.web.client.ResourceAccessException.class, network.getCause());
    }

    @Test void distinguishesBusyServiceFromInvalidResult(@TempDir Path dir) throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        var submitted = new AtomicReference<String>();
        server.createContext("/jobs", exchange -> {
            try (exchange) {
                if (!"Bearer fixture".equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
                    exchange.sendResponseHeaders(401,-1);
                } else if (exchange.getRequestMethod().equals("POST")) {
                    submitted.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                    exchange.sendResponseHeaders(429,-1);
                } else {
                    var bytes = """
                        {"data":{"state":"done","resultUrl":{"jsonUrl":"http://invalid/"}}}
                        """.getBytes(StandardCharsets.UTF_8);
                    exchange.sendResponseHeaders(200,bytes.length);
                    exchange.getResponseBody().write(bytes);
                }
            }
        });
        server.start();
        try {
            var paddle = provider(server);
            var file = Files.writeString(dir.resolve("page-1.png"),"image");
            var deadline = Instant.now().plusSeconds(5);
            var busy = assertThrows(OcrProvider.Temporary.class, () -> paddle.submit(file,true,deadline));
            assertEquals("OCR HTTP 429", busy.getMessage());
            assertTrue(submitted.get().contains("filename=\"page.png\""));
            assertTrue(submitted.get().contains("image"));
            assertTrue(submitted.get().contains("test-model"));
            assertTrue(submitted.get().contains("\"useDocOrientationClassify\":true"));
            var invalid = assertThrows(IOException.class, () -> paddle.await("job",1,deadline));
            assertEquals("无效的 OCR 结果地址", invalid.getMessage());
        } finally {
            server.stop(0);
        }
    }
}
