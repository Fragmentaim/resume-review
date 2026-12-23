package cn.byfragments.resume.sandbox;

import static org.junit.jupiter.api.Assertions.assertEquals;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

class CallbackClientTest {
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
            new CallbackClient(settings).report("editor", event);
            assertEquals(event, Cccc.JSON.readTree(captured.get()));
        } finally {
            server.stop(0);
        }
    }
}
