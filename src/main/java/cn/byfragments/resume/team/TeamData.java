package cn.byfragments.resume.team;

import static cn.byfragments.resume.common.Api.JSON;
import static cn.byfragments.resume.common.ApiError.conflict;

import cn.byfragments.resume.common.ApiError;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.List;
import java.util.UUID;

record TeamData(TeamMapper mapper, String version) {
    private ArrayNode rows(List<String> records) throws JsonProcessingException {
        var rows = JSON.createArrayNode();
        for (var record : records) rows.add(JSON.readTree(record));
        return rows;
    }

    ArrayNode pages() throws JsonProcessingException { return rows(mapper.pages(version)); }

    ArrayNode annotations() throws JsonProcessingException { return rows(mapper.annotations(version)); }

    ArrayNode jobs() throws JsonProcessingException { return rows(mapper.jobs(version)); }

    ObjectNode locations() throws JsonProcessingException {
        var result = JSON.createObjectNode();
        for (var page : pages()) {
            for (var block : page.path("blocks")) {
                var id = block.path("id").asText();
                result.putObject(id)
                        .put("blockId", id)
                        .put("pageNo", page.path("page_no").asInt())
                        .set("quad", block.path("quad"));
            }
        }
        return result;
    }

    void ignore(String id, boolean ignored) {
        if (mapper.ignore(version, id, ignored) == 0) throw ApiError.notFound();
    }

    ObjectNode annotate(String role, JsonNode ids, String issue) throws JsonProcessingException {
        if (!ids.isArray() || ids.isEmpty() || issue.isBlank()) throw conflict("问题和引用的段落不能为空");
        var valid = locations();
        for (var id : ids) {
            if (!id.isTextual() || valid.remove(id.textValue()) == null)
                throw conflict("段落编号无效或重复，请重新读取原文");
        }
        String id = UUID.randomUUID().toString();
        mapper.annotate(version, id, role, ids.toString(), issue.strip());
        return JSON.createObjectNode().put("annotation_id", id);
    }

    ObjectNode match(String title, JsonNode items) {
        if (title.isBlank() || !items.isArray() || items.isEmpty()) throw conflict("请提供岗位名称和要求");
        for (var item : items) {
            if (item.size() != 3
                    || !item.path("matched").isBoolean()
                    || !item.path("requirement").isTextual()
                    || item.path("requirement").textValue().isBlank()
                    || !item.path("reason").isTextual()
                    || item.path("reason").textValue().isBlank()) throw conflict("每条要求需要给出是否满足及依据");
        }
        String id = UUID.randomUUID().toString();
        mapper.match(version, id, title.strip(), items.toString());
        return JSON.createObjectNode().put("job_match_id", id);
    }
}
