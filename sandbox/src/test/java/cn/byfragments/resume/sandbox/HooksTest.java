package cn.byfragments.resume.sandbox;

import static org.junit.jupiter.api.Assertions.*;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

class HooksTest {
    private boolean can(String role,String tool,String path) {
        return Hooks.allowed(role,"test",tool,Cccc.JSON.createObjectNode().put("file_path",path));
    }

    @Test
    void reportsToolEventsWithBearerAndContentLength() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var settings = new TeamSettings(UUID.randomUUID(), "http://127.0.0.1:" + server.getAddress().getPort(),
                Duration.ofMinutes(15), "model", "small", "high", 64000, 786432);
        var captured = new AtomicReference<byte[]>();
        server.createContext("/runtime/editor", exchange -> {
            try (exchange) {
                var headers = exchange.getRequestHeaders();
                if (("Bearer " + settings.token()).equals(headers.getFirst("Authorization"))) {
                    int length = Integer.parseInt(headers.getFirst("Content-Length"));
                    captured.set(exchange.getRequestBody().readNBytes(length));
                }
                exchange.sendResponseHeaders(204, -1);
            }
        });
        server.start();
        try {
            var event = Cccc.JSON.createObjectNode().put("hook_event_name", "PreToolUse").put("tool_name", "Read");
            new Hooks(settings).report("editor", event);
            assertEquals(event, Cccc.JSON.readTree(captured.get()));
        } finally {
            server.stop(0);
        }
    }

    @Test void roleAndSessionBoundaries() {
        assertTrue(can("advisor","Read","draft/resume.html"));
        assertTrue(can("editor","Read","/work/draft/resume.css"));
        assertTrue(can("reviewer","Read","/work/original/page-1.png"));
        assertTrue(can("designer","Read","/state/designer/projects/-work/test/tool-results/cache.png"));
        assertFalse(can("designer","Read","/state/editor/projects/-work/test/tool-results/cache.png"));
        assertFalse(can("designer","Read","/work/../bridge/history.json"));
        assertFalse(can("designer","Write","/work/original/page-1.png"));
        assertTrue(can("designer","Write","/work/tmp/test.txt"));
        assertTrue(can("designer","Edit","/work/draft/resume.css"));
        assertTrue(can("editor","Edit","/work/draft/resume.html"));
        assertFalse(can("editor","Edit","/work/draft/resume.css"));
        assertFalse(can("reviewer","Write","/work/draft/resume.html"));
    }
}
