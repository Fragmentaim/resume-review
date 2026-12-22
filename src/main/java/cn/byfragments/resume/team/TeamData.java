package cn.byfragments.resume.team;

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

record TeamData(TeamMapper mapper, String version) {
    private ArrayNode rows(List<String> records) throws JsonProcessingException {
        var rows = JSON.createArrayNode();
        for (var record : records) rows.add(JSON.readTree(record));
        return rows;
    }

    int pageCount() { return mapper.pageCount(version); }

    ArrayNode pages(Integer page) throws JsonProcessingException { return rows(mapper.pages(version, page)); }

    ArrayNode annotations() throws JsonProcessingException { return rows(mapper.annotations(version)); }

    ArrayNode jobs() throws JsonProcessingException { return rows(mapper.jobs(version)); }

    JsonNode locations() throws JsonProcessingException {
        return JSON.readTree(mapper.locations(version));
    }

    void ignore(UUID id, boolean ignored) {
        if (mapper.ignore(version, id, ignored) == 0) throw ApiError.notFound();
    }

    record Annotation(List<String> block_ids, String problem) {}

    ObjectNode annotate(String role, List<String> ids, String issue) {
        if (ids == null || issue == null) throw conflict("请提供段落编号和问题");
        var created = annotate(role, List.of(new Annotation(ids, issue)));
        return JSON.createObjectNode().set("annotation_id", created.get(0));
    }

    ArrayNode annotate(String role, List<Annotation> annotations) {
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

    record Requirement(String requirement, String reason, boolean matched) {}

    ObjectNode match(String title, List<Requirement> items) {
        if (title.isBlank() || items.isEmpty()) throw conflict("请提供岗位名称和要求");
        for (var item : items)
            if (item.requirement().isBlank() || item.reason().isBlank()) throw conflict("请按工具定义提交参数");
        String id = UUID.randomUUID().toString();
        mapper.match(version, id, title.strip(), JSON.valueToTree(items).toString());
        return JSON.createObjectNode().put("job_match_id", id);
    }
}
