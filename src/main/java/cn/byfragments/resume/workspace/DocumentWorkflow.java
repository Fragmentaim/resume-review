package cn.byfragments.resume.workspace;

import cn.byfragments.resume.common.ApiError;
import cn.byfragments.resume.document.DocumentService;
import cn.byfragments.resume.document.Version;
import cn.byfragments.resume.document.UploadResult;
import cn.byfragments.resume.parsing.PageQueue;
import cn.byfragments.resume.render.Asset;
import cn.byfragments.resume.render.Renderer;
import cn.byfragments.resume.team.TeamService;

import io.opentelemetry.api.GlobalOpenTelemetry;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.trace.StatusCode;

import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.util.concurrent.Semaphore;

@Service
final class DocumentWorkflow {
    private final DocumentService store;
    private final Renderer renderer;
    private final PageQueue queue;
    private final TeamService teams;
    private final Semaphore uploads = new Semaphore(3);
    private static final System.Logger LOG = System.getLogger(DocumentWorkflow.class.getName());

    DocumentWorkflow(DocumentService store, Renderer renderer, PageQueue queue, TeamService teams) {
        this.store = store;
        this.renderer = renderer;
        this.queue = queue;
        this.teams = teams;
    }

    static String title(String requested, String file) {
        String value = requested == null ? "" : requested.strip();
        if (value.isEmpty()) value = file.substring(0, file.length() - Renderer.extension(file).length()).strip();
        if (value.isEmpty()) return "未命名简历";
        if (value.codePointCount(0, value.length()) > 120) return value.substring(0, value.offsetByCodePoints(0, 120));
        return value;
    }

    UploadResult upload(String owner, Version parent, MultipartFile file, String requestedTitle) throws Exception {
        if (!uploads.tryAcquire()) throw new ApiError(503, "upload_busy", "有其它文件正在处理，请稍后再试");
        var trace = GlobalOpenTelemetry.getTracer("resume-review");
        var upload = trace.spanBuilder("document.upload").startSpan();
        try (var scope = upload.makeCurrent()) {
            Asset asset = render(file);
            UploadResult result;
            try {
                result = parent == null
                        ? store.create(owner, title(requestedTitle, asset.originalName()), asset)
                        : store.append(parent, asset, "upload");
            } catch (RuntimeException error) {
                renderer.remove(asset.id());
                throw error;
            }
            upload.setAttribute("version.id", result.uploadedVersionId());
            queue.queuePages(result.uploadedVersionId(), asset.pages().size());
            return result;
        } finally {
            uploads.release();
            upload.end();
        }
    }

    private Asset render(MultipartFile file) throws Exception {
        var span = GlobalOpenTelemetry.getTracer("resume-review").spanBuilder("document.render").startSpan();
        long start = System.nanoTime();
        boolean failed = true;
        try (var input = file.getInputStream()) {
            var asset = renderer.upload(file.getOriginalFilename(), input);
            failed = false;
            return asset;
        } finally {
            if (failed) span.setStatus(StatusCode.ERROR);
            span.end();
            GlobalOpenTelemetry.getMeter("resume-review").histogramBuilder("operation.duration")
                    .setUnit("s").build().record((System.nanoTime() - start) / 1e9,
                        Attributes.builder().put("operation", "document.render").put("failed", failed).build());
        }
    }

    void delete(String owner, String doc, String version) {
        boolean failed = false;
        for (Version v : store.delete(owner, doc, version)) {
            try {
                teams.release(v);
            } catch (Exception e) {
                LOG.log(System.Logger.Level.ERROR, "清理已删除版本 " + v.id(), e);
                failed = true;
            }
        }
        if (failed) throw ApiError.conflict("记录已删除，但文件清理未完成，请刷新并联系管理员");
    }
}
