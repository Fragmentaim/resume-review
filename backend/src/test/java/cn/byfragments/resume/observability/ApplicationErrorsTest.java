package cn.byfragments.resume.observability;

import cn.byfragments.resume.common.Api;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ApplicationErrorsTest {
    @Test void errorWithoutActiveSpanHasInlineDetails() throws Exception {
        var row = Api.JSON.createObjectNode().put("timeUnixNano", "1777000000000000000")
                .put("otlp.name","cn.byfragments.resume.Example").put("content","验证码邮件发送失败");
        var attributes = Api.JSON.readTree("""
                {"exception.type":"java.io.IOException","code.function":"send","code.lineno":"23"}
                """);
        var error = SlsArchive.error(row, attributes);
        assertTrue(error.get("failed").asBoolean());
        assertEquals("application", error.get("kind").asText());
        assertEquals("java.io.IOException", error.at("/entries/0/payload/output/异常类型").asText());
        assertTrue(error.at("/entries/0/payload/output/调用位置").asText().endsWith("send:23"));
    }

    @Test void fullTextMatchesCannotMixDifferentRequests() throws Exception {
        String content = "简评🙂0123456789".repeat(105000);
        var row = Api.JSON.createObjectNode().put("attribute", "{\"lookup\":\"rrabcd\",\"part\":\"output\"}")
                .put("content", Api.JSON.writeValueAsString(content));
        var unrelated = row.deepCopy().put("attribute", "{\"lookup\":\"rranother\",\"part\":\"output\"}")
                .put("content", "\"rrabcd\"");
        var result = SlsArchive.detail("ab-cd", "unused", List.of(row, unrelated));
        assertEquals(content, result.get("output").asText());
    }
}
