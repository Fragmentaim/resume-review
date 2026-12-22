package cn.byfragments.resume.team;

import static cn.byfragments.resume.common.Api.JSON;
import static cn.byfragments.resume.common.ApiError.conflict;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.modelcontextprotocol.common.McpTransportContext;
import io.modelcontextprotocol.spec.McpSchema.*;
import org.springaicommunity.mcp.annotation.McpTool;
import org.springaicommunity.mcp.annotation.McpToolParam;

import java.io.IOException;
import java.nio.file.Files;
import java.util.*;

final class TeamMcp {
    private static TeamSession team(McpTransportContext context) {
        return (TeamSession) context.get("team");
    }

    @McpTool(name = "view_resume", description = "获取原始简历页图，省略 page_no 时查看全部页。")
    public CallToolResult view(McpTransportContext context, @McpToolParam(required = false) Integer page_no)
            throws IOException {
        var team = team(context);
        int count = team.data.pageCount();
        if (count == 0) throw conflict("该版本还没有可用页图");
        if (page_no != null && (page_no < 1 || page_no > count)) throw conflict("页码超出范围");
        var result = CallToolResult.builder();
        int first = page_no == null ? 1 : page_no;
        int last = page_no == null ? count : page_no;
        for (int page = first; page <= last; page++)
            image(result, page, Files.readAllBytes(team.original.resolve("page-" + page + ".png")));
        return result.build();
    }

    @McpTool(name = "get_ocr_blocks", description = "读取原文段落编号、类型、文字和识别状态。")
    public JsonNode blocks(McpTransportContext context, @McpToolParam(required = false) Integer page_no)
            throws IOException {
        var pages = team(context).data.pages(page_no);
        if (pages.isEmpty()) throw conflict(page_no == null ? "该版本还没有可用页图" : "页码超出范围");
        for (var row : pages)
            for (var block : row.path("blocks")) ((ObjectNode) block).retain("id", "label", "text");
        return pages;
    }

    @McpTool(name = "list_annotations", description = "读取本版本的问题和忽略状态。")
    public JsonNode annotations(McpTransportContext context) throws IOException {
        return team(context).data.annotations();
    }

    @McpTool(name = "add_annotation", description = "多个问题用 annotations 数组一次提交，每项包含 block_ids 和 problem。单条也可直接传这两个字段。两种形式任选一种。")
    public JsonNode annotate(McpTransportContext context,
            @McpToolParam(required = false) List<TeamData.Annotation> annotations,
            @McpToolParam(required = false) List<String> block_ids,
            @McpToolParam(required = false) String problem) {
        var team = team(context);
        String role = (String) context.get("role");
        if (annotations != null && (block_ids != null || problem != null)) throw conflict("请选择一种批注格式");
        ObjectNode result = annotations == null ? team.data.annotate(role, block_ids, problem)
                : JSON.createObjectNode().set("annotation_ids", team.data.annotate(role, annotations));
        team.changed(TeamSession.Part.ANNOTATIONS);
        return result;
    }

    @McpTool(name = "show_job_match", description = "提交完整岗位匹配卡片。matched 表示简历有充分证据。")
    public JsonNode match(McpTransportContext context, String job_title, List<TeamData.Requirement> requirements) {
        var team = team(context);
        var result = team.data.match(job_title, requirements);
        team.changed(TeamSession.Part.JOBS);
        return result;
    }

    @McpTool(name = "render_draft", description = "渲染候选稿，查看实际页图。")
    public CallToolResult render(McpTransportContext context) throws IOException {
        var team = team(context);
        var result = CallToolResult.builder();
        int page = 1;
        for (var bytes : team.drafts.render()) image(result, page++, bytes);
        team.changed(TeamSession.Part.DRAFT);
        return result.build();
    }

    @McpTool(name = "submit_draft", description = "将已检查的渲染稿交给用户确认。")
    public JsonNode submit(McpTransportContext context) throws IOException {
        var team = team(context);
        var result = team.drafts.submit();
        team.changed(TeamSession.Part.DRAFT);
        return result;
    }

    private static void image(CallToolResult.Builder result, int page, byte[] bytes) {
        result.addTextContent("第 " + page + " 页")
                .addContent(new ImageContent(null, Base64.getEncoder().encodeToString(bytes), "image/png"));
    }
}
