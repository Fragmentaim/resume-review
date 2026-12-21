package cn.byfragments.resume;

import static cn.byfragments.resume.Api.JSON;
import static cn.byfragments.resume.ApiError.*;
import static cn.byfragments.resume.Sql.*;

import com.fasterxml.jackson.databind.node.ObjectNode;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.UUID;

import javax.sql.DataSource;

record ResumeStore(DataSource db) {
    private static ObjectNode document(ResultSet rs) throws SQLException {
        return JSON.createObjectNode().put("id", rs.getString("id")).put("title", rs.getString("title"))
                .put("currentVersionId", rs.getString("current_version_id"))
                .put("createdAt", rs.getTimestamp("created_at").toInstant().toString())
                .put("updatedAt", rs.getTimestamp("updated_at").toInstant().toString());
    }

    List<ObjectNode> summaries(String owner) throws SQLException {
        try (var c = db.getConnection()) {
            return list(c, """
                SELECT d.*, count(v.id) AS version_count FROM resume_documents d
                LEFT JOIN resume_versions v ON v.document_id=d.id
                WHERE d.owner_id=?::uuid GROUP BY d.id ORDER BY d.updated_at DESC,d.id DESC
                """, rs -> document(rs).put("versionCount", rs.getLong("version_count")), owner);
        }
    }

    static Version version(DataSource db, String owner, String raw) throws SQLException {
        String id = Api.id(raw);
        try (var c = db.getConnection()) {
            Version v = Sql.one(c, """
                SELECT v.* FROM resume_versions v JOIN resume_documents d ON v.document_id=d.id
                WHERE v.id=?::uuid AND d.owner_id=?::uuid
                """, ResumeStore::readVersion, id, owner);
            if (v == null) throw ApiError.notFound();
            return v;
        }
    }

    private static Version readVersion(ResultSet rs) throws SQLException {
        return new Version(rs.getString("id"), rs.getString("document_id"), rs.getString("storage_key"),
                rs.getString("original_name"), rs.getString("source"), rs.getInt("version_no"));
    }

    private static ObjectNode versionJson(ResultSet rs) throws SQLException {
        var result = JSON.createObjectNode().put("id", rs.getString("id")).put("documentId", rs.getString("document_id"))
                .put("versionNo", rs.getInt("version_no")).put("name", rs.getString("name"))
                .put("source", rs.getString("source")).put("createdAt", rs.getTimestamp("created_at").toInstant().toString());
        String parent = rs.getString("parent_version_id");
        if (parent != null) result.put("parentVersionId", parent);
        String name = rs.getString("original_name");
        if (name != null && !name.isEmpty()) result.put("originalName", name);
        return result;
    }

    private static ObjectNode pageJson(int no, int width, int height, String status) {
        return JSON.createObjectNode().put("pageNo", no).put("width", width).put("height", height).put("ocrStatus", status);
    }

    ObjectNode detail(String owner, String id) throws SQLException {
        try (var c = db.getConnection()) {
            var doc = one(c, "SELECT * FROM resume_documents WHERE owner_id=?::uuid AND id=?::uuid",
                    ResumeStore::document, owner, id);
            if (doc == null) throw notFound();
            var versions = new LinkedHashMap<String, ObjectNode>();
            try (var st = c.prepareStatement("""
                SELECT v.*,p.page_no,p.width,p.height,p.ocr_status FROM resume_versions v
                LEFT JOIN resume_pages p ON p.version_id=v.id WHERE v.document_id=?::uuid
                ORDER BY v.version_no DESC,p.page_no
                """)) {
                st.setString(1, id);
                try (var rs = st.executeQuery()) {
                    while (rs.next()) {
                        String key = rs.getString("id");
                        if (!versions.containsKey(key)) versions.put(key, versionJson(rs));
                        int page = rs.getInt("page_no");
                        if (!rs.wasNull()) versions.get(key).withArray("pages").add(pageJson(page,
                                rs.getInt("width"), rs.getInt("height"), rs.getString("ocr_status")));
                    }
                }
            }
            doc.putArray("versions").addAll(versions.values());
            return doc;
        }
    }

    Version parent(String owner, String documentId, String parentId) throws SQLException {
        try (var c = db.getConnection()) {
            var parent = one(c, """
                SELECT v.* FROM resume_versions v JOIN resume_documents d ON v.document_id=d.id
                WHERE d.owner_id=?::uuid AND d.id=?::uuid AND v.id=coalesce(?::uuid,d.current_version_id)
                """, ResumeStore::readVersion, owner, documentId, parentId);
            if (parent == null) throw notFound();
            return parent;
        }
    }

    ObjectNode create(String owner, String title, Asset asset) throws Exception {
        return transaction(db, c -> {
            String documentId = UUID.randomUUID().toString();
            String versionId = UUID.randomUUID().toString();
            var result = one(c, """
                INSERT INTO resume_documents(id,owner_id,title,current_version_id,created_at,updated_at)
                VALUES (?::uuid,?::uuid,?,?::uuid,now(),now()) RETURNING *
                """, ResumeStore::document, documentId, owner, title, versionId);
            insertVersion(c, versionId, documentId, 1, null, "upload", asset);
            return result.put("versionCount", 1);
        });
    }

    private static ObjectNode insertVersion(Connection c, String id, String documentId, int no, String parent,
                                            String source, Asset asset) throws SQLException {
        var version = one(c, """
            INSERT INTO resume_versions(id,document_id,version_no,parent_version_id,source,original_name,storage_key,created_at)
            VALUES (?::uuid,?::uuid,?,?::uuid,?,?,?,now()) RETURNING *
            """, ResumeStore::versionJson, id, documentId, no, parent, source, asset.originalName(), asset.id());
        var pages = version.putArray("pages");
        try (var st = c.prepareStatement("""
            INSERT INTO resume_pages(version_id,page_no,width,height,ocr_status,ocr_job_id)
            VALUES (?::uuid,?,?,?,'queued','')
            """)) {
            st.setString(1, id);
            for (Page p : asset.pages()) {
                st.setInt(2, p.no());
                st.setInt(3, p.width());
                st.setInt(4, p.height());
                st.addBatch();
                pages.add(pageJson(p.no(), p.width(), p.height(), "queued"));
            }
            st.executeBatch();
        }
        return version;
    }

    private static String lock(Connection c, String documentId) throws SQLException {
        String current = one(c, "SELECT current_version_id FROM resume_documents WHERE id=?::uuid FOR UPDATE",
                rs -> rs.getString(1), documentId);
        if (current == null) throw notFound();
        return current;
    }

    static ObjectNode append(DataSource db, Version parent, Asset asset, String source) throws Exception {
        return transaction(db, c -> {
            String current = lock(c, parent.documentId());
            Integer next = one(c, """
                SELECT max(version_no)+1 FROM resume_versions WHERE document_id=?::uuid
                HAVING bool_or(id=?::uuid)
                """, rs -> rs.getInt(1), parent.documentId(), parent.id());
            if (next == null) throw notFound();
            String id = UUID.randomUUID().toString();
            var version = insertVersion(c, id, parent.documentId(), next, parent.id(), source, asset);
            if (!"ai".equals(source) || current.equals(parent.id())) setCurrent(c, parent.documentId(), id);
            return version;
        });
    }

    private static void setCurrent(Connection c, String documentId, String versionId) throws SQLException {
        execute(c, "UPDATE resume_documents SET current_version_id=?::uuid,updated_at=now() WHERE id=?::uuid", versionId, documentId);
    }

    void select(Version version) throws Exception {
        transaction(db, c -> {
            lock(c, version.documentId());
            if (execute(c, """
                UPDATE resume_documents SET current_version_id=?::uuid,updated_at=now()
                WHERE id=?::uuid AND EXISTS (SELECT 1 FROM resume_versions WHERE id=?::uuid)
                """, version.id(), version.documentId(), version.id()) == 0) throw notFound();
            return null;
        });
    }

    void renameDocument(String owner, String id, String title) throws SQLException {
        if (title.isEmpty() || title.codePointCount(0, title.length()) > 120) throw conflict("简历名称应为 1 至 120 个字符");
        try (var c = db.getConnection()) {
            if (execute(c, "UPDATE resume_documents SET title=?,updated_at=now() WHERE id=?::uuid AND owner_id=?::uuid",
                    title, id, owner) == 0) throw notFound();
        }
    }

    void renameVersion(Version version, String name) throws SQLException {
        if (name.codePointCount(0,name.length()) > 40) throw new ApiError(400, "invalid_name", "版本名最多 40 个字符");
        try (var c = db.getConnection()) {
            execute(c, "UPDATE resume_versions SET name=? WHERE id=?::uuid", name, version.id());
        }
    }

    List<Version> delete(String owner, String documentId, String versionId) throws Exception {
        return transaction(db, c -> {
            var doc = one(c, """
                SELECT * FROM resume_documents WHERE owner_id=?::uuid AND id=coalesce(?::uuid,
                    (SELECT document_id FROM resume_versions WHERE id=?::uuid)) FOR UPDATE
                """, ResumeStore::document, owner, documentId, versionId);
            if (doc == null) throw notFound();
            String id = doc.get("id").asText();
            if (versionId != null) {
                var target = one(c, "SELECT * FROM resume_versions WHERE id=?::uuid", ResumeStore::versionJson, versionId);
                if (target == null) throw notFound();
                String next = one(c, """
                    SELECT id FROM resume_versions WHERE document_id=?::uuid AND id<>?::uuid ORDER BY version_no DESC LIMIT 1
                    """, rs -> rs.getString(1), id, versionId);
                if (next == null) throw conflict("只剩一个版本，请在简历库删除整份简历");
                String parent = target.path("parentVersionId").asText(null);
                execute(c, "UPDATE resume_versions SET parent_version_id=?::uuid WHERE parent_version_id=?::uuid", parent, versionId);
                String current = doc.get("currentVersionId").asText();
                if (current.equals(versionId)) current = parent != null ? parent : next;
                setCurrent(c, id, current);
            }
            String filter = versionId == null ? "document_id=?::uuid" : "id=?::uuid";
            String key = versionId == null ? id : versionId;
            for (String table : List.of("annotations", "job_matches", "resume_pages")) {
                execute(c, "DELETE FROM " + table + " WHERE version_id IN (SELECT id FROM resume_versions WHERE " + filter + ")", key);
            }
            var deleted = list(c, "DELETE FROM resume_versions WHERE " + filter + " RETURNING *", ResumeStore::readVersion, key);
            if (versionId == null) execute(c, "DELETE FROM resume_documents WHERE id=?::uuid", id);
            return deleted;
        });
    }
}
