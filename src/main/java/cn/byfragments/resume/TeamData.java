package cn.byfragments.resume;

import static cn.byfragments.resume.Api.JSON;
import static cn.byfragments.resume.ApiError.conflict;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.sql.SQLException;
import java.util.*;

import javax.sql.DataSource;

record TeamData(DataSource db, UUID version) {
    private ArrayNode rows(String sql) throws Exception {
        var list = JSON.createArrayNode();
        try (var c = db.getConnection()) {
            for (String row : Sql.list(c, sql, rs -> rs.getString(1), version))
                list.add(JSON.readTree(row));
        }
        return list;
    }

    ArrayNode pages() throws Exception {
        return rows(
                """
SELECT json_build_object('page_no', page_no, 'status', ocr_status, 'blocks', ocr_blocks)
FROM resume_pages WHERE version_id=? ORDER BY page_no
""");
    }

    ArrayNode annotations() throws Exception {
        return rows(
                """
SELECT json_build_object('id',id,'versionId',version_id,'agentId',agent_id,
        'blockIds',block_ids,'problem',problem,'ignored',ignored,'createdAt',created_at)
FROM annotations WHERE version_id=? ORDER BY created_at
""");
    }

    ArrayNode jobs() throws Exception {
        return rows(
                """
                SELECT json_build_object('id',id,'versionId',version_id,'jobTitle',job_title,
                        'requirements',requirements,'createdAt',created_at)
                FROM job_matches WHERE version_id=? ORDER BY created_at
                """);
    }

    ObjectNode locations() throws Exception {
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

    private int execute(String sql, Object... args) throws SQLException {
        try (var c = db.getConnection()) {
            return Sql.execute(c, sql, args);
        }
    }

    void ignore(String id, boolean ignored) throws SQLException {
        if (execute(
                        "UPDATE annotations SET ignored=? WHERE version_id=? AND id=?",
                        ignored,
                        version,
                        UUID.fromString(id))
                == 0) throw ApiError.notFound();
    }

    ObjectNode annotate(String role, JsonNode ids, String issue) throws Exception {
        if (!ids.isArray() || ids.isEmpty() || issue.isBlank()) throw conflict("问题和引用的段落不能为空");
        var valid = locations();
        for (var id : ids) {
            if (!id.isTextual() || valid.remove(id.textValue()) == null)
                throw conflict("段落编号无效或重复，请重新读取原文");
        }
        var uuid = UUID.randomUUID();
        execute(
                """
INSERT INTO annotations(version_id,id,agent_id,block_ids,problem,ignored,created_at)
VALUES(?,?,?,?::jsonb,?,false,now())
""",
                version,
                uuid,
                role,
                ids.toString(),
                issue.strip());
        return JSON.createObjectNode().put("annotation_id", uuid.toString());
    }

    ObjectNode match(String title, JsonNode items) throws SQLException {
        if (title.isBlank() || !items.isArray() || items.isEmpty()) throw conflict("请提供岗位名称和要求");
        for (var item : items) {
            if (item.size() != 3
                    || !item.path("matched").isBoolean()
                    || !item.path("requirement").isTextual()
                    || item.path("requirement").textValue().isBlank()
                    || !item.path("reason").isTextual()
                    || item.path("reason").textValue().isBlank()) throw conflict("每条要求需要给出是否满足及依据");
        }
        var uuid = UUID.randomUUID();
        execute(
                """
                INSERT INTO job_matches(version_id,id,job_title,requirements,created_at)
                VALUES(?,?,?,?::jsonb,now())
                """,
                version,
                uuid,
                title.strip(),
                items.toString());
        return JSON.createObjectNode().put("job_match_id", uuid.toString());
    }

    boolean published(String key) throws SQLException {
        try (var c = db.getConnection()) {
            return Sql.one(
                    c,
                    "SELECT EXISTS (SELECT 1 FROM resume_versions WHERE storage_key=?)",
                    rs -> rs.getBoolean(1),
                    key);
        }
    }
}
