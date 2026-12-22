package cn.byfragments.resume.team;

import static cn.byfragments.resume.common.Api.JSON;
import static cn.byfragments.resume.common.ApiError.conflict;

import cn.byfragments.resume.common.ApiError;
import cn.byfragments.resume.observability.Telemetry;
import cn.byfragments.resume.revision.Drafts;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.function.Consumer;

@Slf4j
@RequiredArgsConstructor
final class TeamMcp {
    static final Set<String> ROLES = Set.of("advisor", "editor", "designer", "reviewer");
    private static final Set<String> WRITERS = Set.of("editor", "designer");
    private static final Set<String> RENDERERS = Set.of("editor", "designer", "reviewer");
    private static final JsonNode TEXT =
            JSON.createObjectNode().put("type", "string").put("minLength", 1);
    private static final JsonNode PAGE =
            schema(Map.of("page_no", Map.of("type", "integer", "minimum", 1)));
    private static final JsonNode ITEM = schema(
            Map.of("requirement", TEXT, "reason", TEXT, "matched", Map.of("type", "boolean")),
            "requirement", "reason", "matched");
    private static final JsonNode EMPTY = schema(Map.of());

    private record Tool(String name, String description, JsonNode inputSchema) {}

    private static final Map<String, Map<String, Tool>> TOOLS = new HashMap<>();

    private static void register(Tool tool, Set<String> roles) {
        for (String role : roles) {
            TOOLS.computeIfAbsent(role, key -> new LinkedHashMap<>()).put(tool.name(), tool);
        }
    }

    static {
        register(new Tool("view_resume", "获取本次绑定的原始简历页图，省略 page_no 时查看全部页。", PAGE), ROLES);
        register(new Tool("get_ocr_blocks", "读取原文段落编号、类型、文字和识别状态。", PAGE), ROLES);
        register(new Tool("list_annotations", "读取本版本的问题和忽略状态。", EMPTY), ROLES);
        register(new Tool("add_annotation", "用原文段落编号标注一个具体问题。",
                schema(Map.of("block_ids", array(TEXT), "problem", TEXT), "block_ids", "problem")), WRITERS);
        register(new Tool("show_job_match", "按岗位要求提交完整匹配卡片。matched 表示简历有充分证据。",
                schema(Map.of("job_title", TEXT, "requirements", array(ITEM)), "job_title", "requirements")),
                Set.of("editor"));
        register(new Tool("render_draft", "渲染候选稿，查看实际页图。", EMPTY), RENDERERS);
        register(new Tool("submit_draft", "将已检查的渲染稿交给用户确认。", EMPTY), Set.of("reviewer"));
    }

    private static JsonNode schema(Map<String, ?> properties, String... required) {
        var node = JSON.createObjectNode().put("type", "object").put("additionalProperties", false);
        node.set("properties", JSON.valueToTree(properties));
        if (required.length > 0) node.set("required", JSON.valueToTree(required));
        return node;
    }

    private static Map<String, ?> array(JsonNode item) {
        return Map.of("type", "array", "minItems", 1, "items", item);
    }

    private final TeamData data;
    private final Drafts drafts;
    private final Path original;
    private final Telemetry telemetry;
    private final Consumer<TeamSession.Part> notify;

    ObjectNode respond(String role, JsonNode request) {
        var allowed = TOOLS.getOrDefault(role, Map.of());
        var response = JSON.createObjectNode().put("jsonrpc", "2.0");
        response.set("id", request.get("id"));
        switch (request.path("method").asText()) {
            case "initialize" -> response.set("result", JSON.valueToTree(Map.of(
                    "protocolVersion", "2025-06-18",
                    "serverInfo", Map.of("name", "resume", "version", "1.0.0"),
                    "capabilities", Map.of("tools", Map.of()))));
            case "ping" -> response.putObject("result");
            case "tools/list" ->
                    response.putObject("result").set("tools", JSON.valueToTree(allowed.values()));
            case "tools/call" -> {
                var params = request.path("params");
                var tool = allowed.get(params.path("name").asText());
                if (tool == null) {
                    response.putObject("error").put("code", -32602).put("message", "该成员没有此工具权限");
                } else {
                    var args = params.has("arguments") ? params.get("arguments") : JSON.createObjectNode();
                    response.set("result", call(role, tool, args));
                }
            }
            default ->
                    response.putObject("error")
                            .put("code", -32601)
                            .put("message", "method not found");
        }
        return response;
    }

    private ObjectNode call(String role, Tool tool, JsonNode args) {
        var result = JSON.createObjectNode();
        try {
            var content = telemetry.tool(data.version(), role, tool.name, args, () -> invoke(role, tool, args));
            switch (tool.name) {
                case "submit_draft", "render_draft" -> notify.accept(TeamSession.Part.DRAFT);
                case "add_annotation" -> notify.accept(TeamSession.Part.ANNOTATIONS);
                case "show_job_match" -> notify.accept(TeamSession.Part.JOBS);
            }
            result.put("isError", false).set("content", content);
        } catch (Exception e) {
            String message = "工具执行失败";
            if (e instanceof ApiError) message = e.getMessage();
            else
                log.error("团队工具失败 {} {}", tool.name, data.version(), e);
            result.put("isError", true)
                    .putArray("content")
                    .addObject()
                    .put("type", "text")
                    .put("text", message);
        }
        return result;
    }

    private JsonNode invoke(String role, Tool tool, JsonNode args) throws Exception {
        if (!args.isObject()) throw conflict("请按工具定义提交参数");
        var fields = args.fieldNames();
        while (fields.hasNext()) {
            String field = fields.next();
            var definition = tool.inputSchema.get("properties").get(field);
            if (definition == null
                    || (definition.path("type").asText().equals("string")
                            && !args.get(field).isTextual())) throw conflict("请按工具定义提交参数");
        }
        return switch (tool.name) {
            case "get_ocr_blocks", "view_resume" ->
                    read(args.path("page_no"), tool.name.equals("view_resume"));
            case "add_annotation" ->
                    result(
                            data.annotate(
                                    role, args.path("block_ids"), args.path("problem").asText("")));
            case "show_job_match" ->
                    result(
                            data.match(
                                    args.path("job_title").asText(""), args.path("requirements")));
            case "list_annotations" -> result(data.annotations());
            case "render_draft" -> {
                var out = JSON.createArrayNode();
                int number = 1;
                for (var page : drafts.render(role)) addImage(out, number++, page);
                yield out;
            }
            case "submit_draft" -> result(drafts.submit());
            default -> throw conflict("未知操作");
        };
    }

    private static ArrayNode result(JsonNode value) {
        var out = JSON.createArrayNode();
        out.addObject().put("type", "text").put("text", value.toString());
        return out;
    }

    private ArrayNode read(JsonNode page, boolean view) throws Exception {
        Integer number = null;
        if (!page.isMissingNode() && !page.isNull()) {
            if (!page.isIntegralNumber() || !page.canConvertToInt()) throw conflict("请按工具定义提交参数");
            number = page.intValue();
        }
        if (view) {
            int count = data.pageCount();
            if (count == 0) throw conflict("该版本还没有可用页图");
            if (number == null) return images(original, 1, count);
            if (number < 1 || number > count) throw conflict("页码超出范围");
            return images(original, number, number);
        }
        var pages = data.pages(number);
        if (pages.isEmpty()) throw conflict(number == null ? "该版本还没有可用页图" : "页码超出范围");
        for (var row : pages) {
            for (var block : row.path("blocks")) ((ObjectNode) block).retain("id", "label", "text");
        }
        return result(pages);
    }

    private static ArrayNode images(Path dir, int first, int last) throws IOException {
        var out = JSON.createArrayNode();
        for (int n = first; n <= last; n++) {
            addImage(out, n, Files.readAllBytes(dir.resolve("page-" + n + ".png")));
        }
        return out;
    }

    private static void addImage(ArrayNode out, int number, byte[] bytes) {
        out.addObject().put("type", "text").put("text", "第 " + number + " 页");
        out.addObject().put("type", "image").put("mimeType", "image/png").put("data", bytes);
    }
}
