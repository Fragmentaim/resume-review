package cn.byfragments.resume.team;

import static cn.byfragments.resume.common.Api.JSON;

import cn.byfragments.resume.common.ApiError;
import cn.byfragments.resume.observability.Telemetry;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.modelcontextprotocol.common.McpTransportContext;
import io.modelcontextprotocol.json.schema.jackson2.DefaultJsonSchemaValidator;
import io.modelcontextprotocol.server.McpServer;
import io.modelcontextprotocol.server.McpStatelessServerFeatures.SyncToolSpecification;
import io.modelcontextprotocol.server.McpStatelessServerHandler;
import io.modelcontextprotocol.spec.McpError;
import io.modelcontextprotocol.spec.McpSchema.*;
import io.modelcontextprotocol.spec.McpStatelessServerTransport;
import lombok.extern.slf4j.Slf4j;
import org.springaicommunity.mcp.provider.tool.SyncStatelessMcpToolProvider;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

import java.util.*;

@Component
@Slf4j
final class TeamProtocol {
    static final Set<String> ROLES = Set.of("advisor", "editor", "designer", "reviewer");
    private final Map<String, McpStatelessServerHandler> handlers = new HashMap<>();
    private final DefaultJsonSchemaValidator validator = new DefaultJsonSchemaValidator(JSON);
    private final Telemetry telemetry;

    TeamProtocol(Telemetry telemetry) {
        this.telemetry = telemetry;
        // Keep internal exception details out of the SDK's default text responses.
        var tools = new SyncStatelessMcpToolProvider(List.of(new TeamMcp())) {
            @Override protected Class<? extends Throwable> doGetToolCallException() { return ApiError.class; }
        }.getToolSpecifications().stream().map(this::checked).toList();
        for (var role : ROLES) {
            var allowed = tools.stream().filter(t -> allowed(role, t.tool().name())).toList();
            McpServer.sync(new McpStatelessServerTransport() {
                public void setMcpHandler(McpStatelessServerHandler handler) { handlers.put(role, handler); }
                public Mono<Void> closeGracefully() { return Mono.empty(); }
            }).serverInfo("resume", "1.0.0").immediateExecution(true).tools(allowed).build();
        }
    }

    private static boolean allowed(String role, String tool) {
        return switch (tool) {
            case "view_resume", "get_ocr_blocks", "list_annotations" -> true;
            case "add_annotation" -> role.equals("editor") || role.equals("designer");
            case "show_job_match" -> role.equals("editor");
            case "render_draft" -> !role.equals("advisor");
            case "submit_draft" -> role.equals("reviewer");
            default -> false;
        };
    }

    JSONRPCResponse respond(TeamSession team, String role, JSONRPCRequest request) {
        if (request.method() == null) throw ApiError.conflict("缺少 MCP 方法");
        var context = McpTransportContext.create(Map.of("team", team, "role", role));
        return handlers.get(role).handleRequest(context, request)
                .onErrorReturn(McpError.class, new JSONRPCResponse("2.0", request.id(), null,
                        new JSONRPCResponse.JSONRPCError(ErrorCodes.METHOD_NOT_FOUND, "method not found", null)))
                .block();
    }

    private SyncToolSpecification checked(SyncToolSpecification spec) {
        var tool = spec.tool();
        ObjectNode input = JSON.valueToTree(tool.inputSchema());
        input.put("additionalProperties", false);
        for (var property : input.path("properties"))
            if (property.get("items") instanceof ObjectNode item && item.has("properties"))
                item.put("additionalProperties", false);
        var schema = JSON.convertValue(input, new TypeReference<Map<String, Object>>() {});
        var definition = Tool.builder().name(tool.name()).description(tool.description())
                .inputSchema(JSON.convertValue(input, JsonSchema.class)).build();
        return new SyncToolSpecification(definition, (context, request) -> {
            var team = (TeamSession) context.get("team");
            var role = (String) context.get("role");
            try {
                Map<String, Object> args = Objects.requireNonNullElse(request.arguments(), Map.of());
                if (!validator.validate(schema, args).valid()) throw ApiError.conflict("请按工具定义提交参数");
                return telemetry.tool(team.id(), role, request.name(), args,
                        () -> spec.callHandler().apply(context, request));
            } catch (Exception e) {
                var cause = e.getCause() instanceof ApiError ? e.getCause() : e;
                if (!(cause instanceof ApiError)) log.error("团队工具失败 {} {}", request.name(), team.id(), e);
                return CallToolResult.builder().isError(true)
                        .addTextContent(cause instanceof ApiError ? cause.getMessage() : "工具执行失败").build();
            }
        });
    }
}
