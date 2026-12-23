package cn.byfragments.resume.team.data;

import static cn.byfragments.resume.common.Api.JSON;
import static cn.byfragments.resume.common.ApiError.conflict;

import cn.byfragments.resume.common.ApiError;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.HashSet;
import java.util.List;
import java.util.UUID;

public record TeamData(TeamMapper mapper, String version) {
    public int pageCount() { return mapper.pageCount(version); }

    public JsonNode pages(Integer page) throws JsonProcessingException { return JSON.readTree(mapper.pages(version, page)); }

    public JsonNode annotations() throws JsonProcessingException { return JSON.readTree(mapper.annotations(version)); }

    public JsonNode jobs() throws JsonProcessingException { return JSON.readTree(mapper.jobs(version)); }

    public JsonNode locations() throws JsonProcessingException {
        return JSON.readTree(mapper.locations(version));
    }

    public void ignore(UUID id, boolean ignored) {
        if (mapper.ignore(version, id, ignored) == 0) throw ApiError.notFound();
    }

    public record Annotation(List<String> block_ids, String problem) {}

    public ArrayNode annotate(String role, List<Annotation> annotations) {
        if (annotations.isEmpty()) throw conflict("请至少提供一条批注");
        var valid = mapper.blockIds(version);
        var rows = JSON.createArrayNode();
        var ids = JSON.createArrayNode();
        for (var annotation : annotations) {
            var blocks = annotation.block_ids();
            if (blocks.isEmpty() || annotation.problem().isBlank()) throw conflict("问题和引用的段落不能为空");
            if (!valid.containsAll(blocks) || new HashSet<>(blocks).size() != blocks.size())
                throw conflict("段落编号无效或重复，请重新读取原文");
            String id = UUID.randomUUID().toString();
            ids.add(id);
            rows.addObject().put("id", id).put("problem", annotation.problem().strip())
                    .set("block_ids", JSON.valueToTree(blocks));
        }
        mapper.annotate(version, role, rows.toString());
        return ids;
    }

    public record Requirement(String requirement, String reason, boolean matched) {}

    public ObjectNode match(String title, List<Requirement> items) {
        if (title.isBlank() || items.isEmpty()) throw conflict("请提供岗位名称和要求");
        for (var item : items)
            if (item.requirement().isBlank() || item.reason().isBlank()) throw conflict("请按工具定义提交参数");
        String id = UUID.randomUUID().toString();
        mapper.match(version, id, title.strip(), JSON.valueToTree(items).toString());
        return JSON.createObjectNode().put("job_match_id", id);
    }
}
