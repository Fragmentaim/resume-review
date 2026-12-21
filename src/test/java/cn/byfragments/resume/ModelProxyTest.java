package cn.byfragments.resume;

import static org.junit.jupiter.api.Assertions.*;

import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.trace.Span;

import org.junit.jupiter.api.Test;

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
        for (String line:samples.lines().toList()) usage.event(Api.JSON.readTree(line));
        usage.finish();
        assertEquals(301,usage.input);
        assertEquals(200,usage.cached);
        assertEquals(35,usage.output);
        assertEquals("原文批注",usage.text.toString());
    }
}
