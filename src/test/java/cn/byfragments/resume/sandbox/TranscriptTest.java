package cn.byfragments.resume.sandbox;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.*;

class TranscriptTest {
    @TempDir Path tmp;
    final Transcript history = new Transcript();

    void append(String actor, String text) throws Exception {
        Path file =
                Files.createDirectories(tmp.resolve(actor + "/projects/-work"))
                        .resolve("test.jsonl");
        Files.writeString(file, text, StandardOpenOption.APPEND, StandardOpenOption.CREATE);
        history.update(file);
    }

    @Test
    void incompleteLineAndImageOmission() throws Exception {
        append(
                "editor",
                """
{"type":"assistant","message":{"content":[{"type":"thinking","thinking":"secret"},{"type":"text","text":"核对原文"},{"type":"tool_use","id":"c1","name":"mcp__resume__view_resume","input":{"data":"secret"}}]}}
""");
        append(
                "editor",
                "{\"type\":\"user\",\"message\":{\"content\":[{\"type\":\"tool_result\",\"tool_use_id\":\"c1\",");
        assertEquals("running", history.snapshot().get(1).get("status").asText());
        append("editor", "\"content\":\"secret\"}]}}\n");
        var parts = history.snapshot();
        assertEquals(2, parts.size());
        assertEquals("editor", parts.get(1).get("actor").asText());
        assertEquals("done", parts.get(1).get("status").asText());
        assertFalse(parts.toString().contains("secret"));
    }

    @Test
    void independentRolesAndReorderedCalls() throws Exception {
        String success =
                """
{"timestamp":"03","type":"user","message":{"content":[{"type":"tool_result","tool_use_id":"c","content":[{"type":"text","text":"首段"},{"type":"image","source":{"data":"secret"}}]}]}}
""";
        String use =
                """
{"timestamp":"02","type":"assistant","message":{"content":[{"type":"tool_use","id":"c","name":"mcp__resume__get_ocr_blocks","input":{"page_no":2,"token":"secret"}}]}}
""";
        append("advisor", success);
        append("editor", success.replace("\"tool_use_id\"", "\"is_error\":true,\"tool_use_id\""));
        assertTrue(history.snapshot().isEmpty());
        append("advisor", use);
        append("editor", use);
        append(
                "editor",
                """
{"timestamp":"01","type":"assistant","message":{"content":[{"type":"text","text":"检查第二页"}]}}
""");
        var parts = history.snapshot();
        assertEquals(3, parts.size());
        assertEquals("检查第二页", parts.get(0).get("text").asText());
        assertEquals("done", parts.get(1).get("status").asText());
        assertEquals("failed", parts.get(2).get("status").asText());
        assertEquals(1, parts.get(1).get("images").asInt());
        assertEquals("首段", parts.get(1).get("output").get(0).asText());
        assertEquals(2, parts.get(1).get("input").get("page_no").asInt());
        assertFalse(parts.toString().contains("secret"));
    }
}
