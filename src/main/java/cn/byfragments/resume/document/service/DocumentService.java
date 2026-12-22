package cn.byfragments.resume.document.service;

import static cn.byfragments.resume.common.ApiError.*;

import cn.byfragments.resume.common.ApiError;
import cn.byfragments.resume.document.dto.DocumentDetail;
import cn.byfragments.resume.document.dto.DocumentSummary;
import cn.byfragments.resume.document.dto.PageInfo;
import cn.byfragments.resume.document.dto.SavedVersion;
import cn.byfragments.resume.document.entity.Document;
import cn.byfragments.resume.document.entity.Version;
import cn.byfragments.resume.document.mapper.DocumentMapper;
import cn.byfragments.resume.document.mapper.VersionMapper;
import cn.byfragments.resume.render.Asset;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import lombok.RequiredArgsConstructor;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class DocumentService {
    private final DocumentMapper documents;
    private final VersionMapper versions;

    public List<DocumentSummary> summaries(UUID owner) {
        return documents.summaries(owner);
    }

    public Version version(UUID owner, UUID id) {
        var version = versions.owned(owner, id);
        if (version == null) throw notFound();
        return version;
    }

    public DocumentDetail detail(UUID owner, UUID id) {
        var doc = documents.selectOne(Wrappers.<Document>query()
                .eq("id", id).eq("owner_id", owner));
        if (doc == null) throw notFound();
        var pages = versions.pages(id).stream().collect(Collectors.groupingBy(PageInfo::versionId));
        var saved = versions.selectList(Wrappers.<Version>query()
                .eq("document_id", id).orderByDesc("version_no")).stream()
                .map(v -> new SavedVersion(v, pages.getOrDefault(v.id(), List.of()))).toList();
        return new DocumentDetail(doc, saved);
    }

    public Version parent(UUID owner, UUID doc, UUID parentId) {
        var parent = versions.parent(owner, doc, parentId);
        if (parent == null) throw notFound();
        return parent;
    }

    public boolean published(String key) {
        return versions.exists(Wrappers.<Version>query().eq("storage_key", key));
    }

    @Transactional
    public DocumentSummary create(UUID owner, String title, Asset asset) {
        UUID id = UUID.randomUUID();
        var doc = documents.create(owner, title, id);
        versions.insertVersion(id, doc.id(), 1, null, "upload", asset);
        versions.insertPages(id, asset.pages());
        return doc;
    }

    @Transactional
    public SavedVersion append(Version parent, Asset asset, String source) {
        UUID id = UUID.randomUUID();
        Integer next = documents.reserve(parent, id, source);
        if (next == null) throw notFound();
        var version = versions.insertVersion(id, parent.documentId(), next, parent.id(), source, asset);
        if (version == null) throw notFound();
        versions.insertPages(id, asset.pages());
        return new SavedVersion(version, asset.pages().stream()
                .map(p -> new PageInfo(id, p.no(), p.width(), p.height(), "queued")).toList());
    }

    public void select(UUID owner, UUID id) {
        try {
            if (documents.selectVersion(owner, id) == 0) throw notFound();
        } catch (DataIntegrityViolationException error) {
            // A concurrent delete can commit while the selection waits for the document row.
            if (error.getMostSpecificCause() instanceof SQLException sql && "23503".equals(sql.getSQLState())) throw notFound();
            throw error;
        }
    }

    public void renameDocument(UUID owner, UUID id, String title) {
        if (title.isEmpty() || title.codePointCount(0, title.length()) > 120) throw conflict("简历名称应为 1 至 120 个字符");
        if (documents.renameDocument(owner, id, title) == 0) throw notFound();
    }

    public void renameVersion(UUID owner, UUID id, String name) {
        if (name.codePointCount(0,name.length()) > 40) throw new ApiError(400, "invalid_name", "版本名最多 40 个字符");
        if (versions.renameVersion(owner, id, name) == 0) throw notFound();
    }

    @Transactional
    public List<Version> deleteDocument(UUID owner, UUID id) {
        if (documents.deleteByMap(Map.of("id", id, "owner_id", owner)) == 0) throw notFound();
        return versions.removeVersions(id);
    }

    @Transactional
    public Version deleteVersion(UUID owner, UUID id) {
        var doc = documents.lockForVersion(owner, id);
        if (doc == null) throw notFound();
        var target = versions.removal(doc.id(), id);
        if (target == null) throw notFound();
        if (target.fallback() == null) throw conflict("只剩一个版本，请在简历库删除整份简历");
        versions.update(Wrappers.<Version>update()
                .set("parent_version_id", target.parent()).eq("parent_version_id", id));
        if (id.equals(doc.currentVersionId())) documents.selectVersion(owner, target.fallback());
        return versions.removeVersion(id);
    }
}
