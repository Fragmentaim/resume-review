package cn.byfragments.resume.observability;

import static org.junit.jupiter.api.Assertions.*;

import cn.byfragments.resume.common.Api;

import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.trace.Span;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletResponse;
import java.io.ByteArrayInputStream;
import static java.nio.charset.StandardCharsets.UTF_8;

class ModelProxyTest {
    @Test void extractsPublicTextAndUsage() throws Exception {
        var usage = new ModelProxy.Usage(Span.getInvalid(),OpenTelemetry.noop().getMeter("test"),"editor",System.nanoTime());
        String samples = """
            {"type":"message_start","message":{"usage":{"input_tokens":301,"cache_read_input_tokens":200}}}
            {"type":"content_block_delta","delta":{"thinking":"private"}}
            {"type":"content_block_delta","delta":{"text":"原文"}}
            {"type":"content_block_delta","delta":{"text":"批注"}}
            {"type":"message_delta","usage":{"output_tokens":35}}
            """;
        String stream = samples.lines().map(line -> "data: " + line + "\n\n")
                .collect(java.util.stream.Collectors.joining()) + "data: [DONE]\n\n";
        var response = new MockHttpServletResponse();
        ModelProxy proxy = new ModelProxy((path, body) -> new ModelProvider.Response(200, "text/event-stream",
                new ByteArrayInputStream(stream.getBytes(UTF_8))));
        proxy.forward("/v1/messages", new byte[0], response, usage);
        assertArrayEquals(stream.getBytes(UTF_8), response.getContentAsByteArray());
        usage.finish();
        assertEquals(301,usage.input);
        assertEquals(200,usage.cached);
        assertEquals(35,usage.output);
        assertEquals("原文批注",usage.text.toString());
    }
}
