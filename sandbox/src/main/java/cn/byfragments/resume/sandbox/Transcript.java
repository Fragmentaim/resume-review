package cn.byfragments.resume.sandbox;

import static cn.byfragments.resume.sandbox.Cccc.JSON;

import static java.nio.charset.StandardCharsets.UTF_8;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;

import org.springframework.stereotype.Component;

import java.io.*;
import java.nio.file.Path;
import java.util.*;

@Component
final class Transcript {

    private static final Set<String> PUBLIC_INPUT =
            Set.of(
                    "file_path",
                    "old_string",
                    "new_string",
                    "content",
                    "page_no",
                    "block_ids",
                    "problem",
                    "job_title",
                    "requirements",
                    "html",
                    "css",
                    "title",
                    "assignee",
                    "notes",
                    "action",
                    "text",
                    "to",
                    "insight",
                    "mode",
                    "detail",
                    "checklist",
                    "question",
                    "status",
                    "limit");
    private final Map<Path, JsonLines> readers = new HashMap<>();
    private final List<ObjectNode> parts = new ArrayList<>();

    synchronized List<ObjectNode> snapshot() {
        var result = new ArrayList<ObjectNode>();
        for (var part : parts) {
            if (part.has("call") && !part.has("tool")) continue;
            var copy = part.deepCopy();
            if (copy.path("tool").asText().equals("view_resume")
                    && copy.path("status").asText().equals("done")) copy.remove("output");
            result.add(copy);
        }
        result.sort(Comparator.comparing(p -> p.path("ts").asText()));
        return result;
    }

    synchronized void update(Path file) throws IOException {
        String actor = file.getParent().getParent().getParent().getFileName().toString();
        readers.computeIfAbsent(file, path -> new JsonLines(path, 0))
                .read(record -> append(actor, record));
    }

    private void append(String actor, JsonNode record) throws IOException {
        var content = record.path("message").path("content");
        if (record.path("isSidechain").asBoolean() || !content.isArray()) return;
        var timestamp = record.path("timestamp").asText("");
        for (var block : content) {
            switch (record.path("type").asText() + ":" + block.path("type").asText()) {
                case "assistant:text" ->
                        parts.add(
                                JSON.createObjectNode()
                                        .put("actor", actor)
                                        .put("ts", timestamp)
                                        .put("text", block.path("text").asText()));
                case "assistant:tool_use" -> {
                    String id = block.path("id").asText("");
                    if (id.isEmpty()) continue;
                    var part =
                            tool(actor, id)
                                    .put("ts", timestamp)
                                    .put(
                                            "tool",
                                            block.path("name")
                                                    .asText()
                                                    .replaceFirst("^mcp__(resume|cccc)__", ""));
                    if (block.path("input") instanceof ObjectNode args) {
                        args.retain(PUBLIC_INPUT);
                        if (!args.isEmpty())
                            part.set(
                                    "input",
                                    JSON.writeValueAsBytes(args).length > 8192
                                            ? JSON.createObjectNode().put("summary", "输入较长，仅展示调用结果")
                                            : args);
                    }
                }
                case "user:tool_result" -> {
                    String id = block.path("tool_use_id").asText("");
                    if (id.isEmpty()) continue;
                    var part =
                            tool(actor, id)
                                    .put(
                                            "status",
                                            block.path("is_error").asBoolean() ? "failed" : "done");
                    output(part, block.path("content"));
                }
            }
        }
        if (parts.size() > 200) parts.subList(0, parts.size() - 200).clear();
    }

    private ObjectNode tool(String actor, String id) {
        for (int i = parts.size() - 1; i >= 0; i--) {
            var part = parts.get(i);
            if (id.equals(part.path("call").asText()) && actor.equals(part.path("actor").asText()))
                return part;
        }
        var item =
                JSON.createObjectNode()
                        .put("actor", actor)
                        .put("call", id)
                        .put("status", "running");
        parts.add(item);
        return item;
    }

    private static void output(ObjectNode part, JsonNode content) {
        var texts = JSON.createArrayNode();
        int images = 0, remaining = 8192;
        if (content.isTextual())
            content =
                    JSON.createArrayNode()
                            .add(JSON.createObjectNode().put("type", "text").set("text", content));
        for (var block : content) {
            String type = block.path("type").asText();
            if (type.equals("image")) images++;
            if (!type.equals("text") || remaining == 0) continue;
            String text = block.path("text").asText();
            if (text.startsWith("[Image:")) continue;
            byte[] bytes = text.getBytes(UTF_8);
            if (bytes.length > remaining) {
                int end = remaining;
                while (end > 0 && (bytes[end] & 0xc0) == 0x80) end--;
                texts.add(new String(bytes, 0, end, UTF_8) + "…");
                remaining = 0;
            } else {
                texts.add(text);
                remaining -= bytes.length;
            }
        }
        if (images > 0) part.put("images", images);
        if (!texts.isEmpty()) part.set("output", texts);
    }
}
