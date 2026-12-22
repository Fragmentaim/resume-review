package cn.byfragments.resume.document;

import static cn.byfragments.resume.common.ApiError.*;

import cn.byfragments.resume.common.Api;
import cn.byfragments.resume.common.ApiError;
import cn.byfragments.resume.render.Asset;

import lombok.RequiredArgsConstructor;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class DocumentService {
    private final DocumentMapper mapper;

    public List<DocumentSummary> summaries(UUID owner) {
        return mapper.summaries(owner);
    }

    public Version version(UUID owner, String raw) {
        var version = mapper.owned(owner, Api.id(raw));
        if (version == null) throw notFound();
        return version;
    }

    public DocumentDetail detail(UUID owner, String id) {
        var doc = mapper.document(owner, id);
        if (doc == null) throw notFound();
        var pages = mapper.pages(id).stream().collect(Collectors.groupingBy(PageInfo::versionId));
        var versions = mapper.versions(id).stream()
                .map(v -> new SavedVersion(v, pages.getOrDefault(v.id(), List.of()))).toList();
        return new DocumentDetail(doc, versions);
    }

    public Version parent(UUID owner, UUID doc, UUID parentId) {
        var parent = mapper.parent(owner, doc, parentId);
        if (parent == null) throw notFound();
        return parent;
    }

    public boolean published(String key) {
        return mapper.published(key);
    }

    @Transactional
    public DocumentSummary create(UUID owner, String title, Asset asset) {
        String id = UUID.randomUUID().toString();
        var doc = mapper.create(owner, title, id);
        mapper.insertVersion(id, doc.id(), 1, null, "upload", asset);
        mapper.insertPages(id, asset.pages());
        return doc;
    }

    @Transactional
    public SavedVersion append(Version parent, Asset asset, String source) {
        String current = mapper.lock(parent.documentId());
        Integer next = mapper.nextNumber(parent);
        if (next == null) throw notFound();
        String id = UUID.randomUUID().toString();
        var version = mapper.insertVersion(id, parent.documentId(), next, parent.id(), source, asset);
        mapper.insertPages(id, asset.pages());
        if (parent.shouldSelectChild(source, current)) mapper.selectVersion(parent.documentId(), id);
        return new SavedVersion(version, asset.pages().stream()
                .map(p -> new PageInfo(id,p.no(),p.width(),p.height(),"queued")).toList());
    }

    @Transactional
    public void select(UUID owner, String id) {
        var version = version(owner, id);
        mapper.lock(version.documentId());
        if (mapper.selectVersion(version.documentId(), version.id()) == 0) throw notFound();
    }

    public void renameDocument(UUID owner, UUID id, String title) {
        if (title.isEmpty() || title.codePointCount(0, title.length()) > 120) throw conflict("简历名称应为 1 至 120 个字符");
        if (mapper.renameDocument(owner,id,title) == 0) throw notFound();
    }

    public void renameVersion(UUID owner, UUID id, String name) {
        if (name.codePointCount(0,name.length()) > 40) throw new ApiError(400, "invalid_name", "版本名最多 40 个字符");
        if (mapper.renameVersion(owner, id, name) == 0) throw notFound();
    }

    @Transactional
    public List<Version> delete(UUID owner, String documentId, String versionId) {
        var doc = mapper.lockForDelete(owner, documentId, versionId);
        if (doc == null) throw notFound();
        String id = doc.id();
        if (versionId != null) {
            var versions = mapper.versions(id);
            var target = versions.stream().filter(v -> v.id().equals(versionId)).findFirst().orElseThrow(ApiError::notFound);
            if (versions.size() == 1) throw conflict("只剩一个版本，请在简历库删除整份简历");
            String parent = target.parentVersionId();
            mapper.reparent(versionId, parent);
            String current = doc.currentVersionId();
            if (versionId.equals(current)) {
                String fallback = parent != null ? parent : versions.stream().map(Version::id)
                        .filter(candidate -> !candidate.equals(versionId)).findFirst().orElseThrow();
                mapper.selectVersion(id, fallback);
            }
        }
        mapper.removeAnnotations(id,versionId);
        mapper.removeMatches(id,versionId);
        mapper.removePages(id,versionId);
        var deleted = mapper.removeVersions(id,versionId);
        if (versionId == null) mapper.removeDocument(id);
        return deleted;
    }
}
