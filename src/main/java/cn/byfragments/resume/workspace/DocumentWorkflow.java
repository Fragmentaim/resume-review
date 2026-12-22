package cn.byfragments.resume.workspace;

import cn.byfragments.resume.common.ApiError;
import cn.byfragments.resume.document.DocumentService;
import cn.byfragments.resume.document.UploadResult;
import cn.byfragments.resume.document.Version;
import cn.byfragments.resume.observability.Telemetry;
import cn.byfragments.resume.parsing.PageQueue;
import cn.byfragments.resume.render.Asset;
import cn.byfragments.resume.render.Renderer;
import cn.byfragments.resume.team.TeamService;

import lombok.extern.slf4j.Slf4j;

import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Semaphore;

@Service
@Slf4j
record DocumentWorkflow(DocumentService store, Renderer renderer, PageQueue queue,
                        TeamService teams, Semaphore uploads, Telemetry telemetry) {
    static String title(String requested, String file) {
        String value = requested == null ? "" : requested.strip();
        if (value.isEmpty()) value = file.substring(0, file.length() - Renderer.extension(file).length()).strip();
        if (value.isEmpty()) return "未命名简历";
        if (value.codePointCount(0, value.length()) > 120) return value.substring(0, value.offsetByCodePoints(0, 120));
        return value;
    }

    UploadResult upload(UUID owner, Version parent, MultipartFile file, String requestedTitle) throws Exception {
        try (var upload = telemetry.start("document.upload")) {
            var asset = render(file);
            UploadResult result;
            try {
                result = parent == null
                        ? store.create(owner, title(requestedTitle, asset.originalName()), asset)
                        : store.append(parent, asset, "upload");
            } catch (RuntimeException error) {
                remove(asset.id());
                throw error;
            }
            String id = result.uploadedVersionId();
            upload.version(id);
            queue.queuePages(id, asset.pages().size());
            upload.success();
            return result;
        }
    }

    private Asset render(MultipartFile file) throws Exception {
        if (!uploads.tryAcquire()) throw new ApiError(503, "upload_busy", "有其它文件正在处理，请稍后再试");
        try (var render = telemetry.start("document.render"); var input = file.getInputStream()) {
            var asset = renderer.upload(file.getOriginalFilename(), input);
            render.success();
            return asset;
        } finally {
            uploads.release();
        }
    }

    void deleteDocument(UUID owner, UUID id) {
        clean(store.delete(owner, id.toString(), null));
    }

    void deleteVersion(UUID owner, UUID id) {
        clean(store.delete(owner, null, id.toString()));
    }

    private void clean(List<Version> versions) {
        boolean failed = false;
        for (var v : versions) {
            try {
                teams.release(v);
            } catch (Exception e) {
                log.error("清理团队失败 {}", v.id(), e);
                failed = true;
            }
            if (!remove(v.storageKey())) failed = true;
        }
        if (failed) throw ApiError.conflict("记录已删除，但资源清理未完成，请刷新并联系管理员");
    }

    private boolean remove(String key) {
        try {
            renderer.remove(key);
            return true;
        } catch (IOException e) {
            log.error("清理版本文件失败 {}", key, e);
            return false;
        }
    }
}
