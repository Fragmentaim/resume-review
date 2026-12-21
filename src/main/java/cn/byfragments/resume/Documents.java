package cn.byfragments.resume;

import static cn.byfragments.resume.Api.*;

import static java.nio.charset.StandardCharsets.UTF_8;

import com.fasterxml.jackson.databind.node.ObjectNode;

import io.javalin.Javalin;
import io.javalin.http.Context;
import io.opentelemetry.api.GlobalOpenTelemetry;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.trace.StatusCode;

import org.eclipse.jetty.server.InclusiveByteRange;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.Semaphore;

import javax.sql.DataSource;

final class Documents {
    private final ResumeStore store;
    private final Renderer renderer;
    private final PageQueue queue;
    private final Semaphore uploads = new Semaphore(3);
    private static final System.Logger LOG = System.getLogger("Documents");

    Documents(DataSource db, Renderer renderer, PageQueue queue) {
        this.store = new ResumeStore(db);
        this.renderer = renderer;
        this.queue = queue;
    }

    void routes(Javalin app, Teams teams) {
        String docs = "/api/documents";
        String doc = docs + "/{id}";
        String version = "/api/versions/{id}";
        app.get(docs, ctx -> ctx.json(store.summaries(user(ctx).id())));
        app.post(docs, ctx -> upload(ctx, null));
        app.post(doc + "/versions", ctx -> upload(ctx, id(ctx.pathParam("id"))));
        app.get(doc, ctx -> ctx.json(store.detail(user(ctx).id(), id(ctx.pathParam("id")))));
        app.patch(doc, ctx -> {
            store.renameDocument(user(ctx).id(), id(ctx.pathParam("id")), body(ctx).path("title").asText("").strip());
            ctx.status(204);
        });
        app.delete(doc, ctx -> delete(ctx, teams, id(ctx.pathParam("id")), null));
        app.delete(version, ctx -> delete(ctx, teams, null, id(ctx.pathParam("id"))));
        app.put(version + "/selection", ctx -> {
            store.select(owned(ctx));
            ctx.status(204);
        });
        app.patch(version, ctx -> {
            store.renameVersion(owned(ctx), body(ctx).path("name").asText("").strip());
            ctx.status(204);
        });
        app.get(version + "/file", this::file);
    }

    private Version owned(Context ctx) throws Exception {
        return ResumeStore.version(store.db(), user(ctx).id(), ctx.pathParam("id"));
    }

    static String title(String requested, String file) {
        String value = requested == null ? "" : requested.strip();
        if (value.isEmpty()) value = file.substring(0, file.length() - Renderer.extension(file).length()).strip();
        if (value.isEmpty()) return "未命名简历";
        if (value.codePointCount(0, value.length()) > 120) return value.substring(0, value.offsetByCodePoints(0, 120));
        return value;
    }

    private static ApiError tooLarge() {
        return new ApiError(413, "file_size", "文件大小不能超过 10 MB");
    }

    private void upload(Context ctx, String doc) throws Exception {
        if (!uploads.tryAcquire()) throw new ApiError(503, "upload_busy", "有其它文件正在处理，请稍后再试");
        var trace = GlobalOpenTelemetry.getTracer("resume-review");
        var upload = trace.spanBuilder("document.upload").startSpan();
        try (var scope = upload.makeCurrent()) {
            if (ctx.req().getContentLengthLong() > (10L << 20) + (256 << 10)) throw tooLarge();
            var file = ctx.uploadedFile("file");
            if (file == null) throw new ApiError(400, "upload", "请上传简历文件");
            if (file.size() > 10 * 1024 * 1024) throw tooLarge();
            String owner = user(ctx).id();
            Version parent = null;
            if (doc != null) {
                String raw = ctx.formParam("parentVersionId");
                parent = store.parent(owner, doc, raw == null || raw.isEmpty() ? null : id(raw));
            }
            var render = trace.spanBuilder("document.render").startSpan();
            long start = System.nanoTime();
            Asset asset;
            boolean failed = true;
            try (var input = file.content()) {
                asset = renderer.upload(file.filename(), input);
                failed = false;
            } finally {
                if (failed) render.setStatus(StatusCode.ERROR);
                render.end();
                GlobalOpenTelemetry.getMeter("resume-review").histogramBuilder("operation.duration")
                    .setUnit("s").build().record((System.nanoTime()-start)/1e9,
                        Attributes.builder().put("operation","document.render").put("failed",failed).build());
            }
            ObjectNode result;
            try {
                result = parent == null ? store.create(owner, title(ctx.formParam("title"), asset.originalName()), asset)
                        : ResumeStore.append(store.db(), parent, asset, "upload");
            } catch (Exception e) {
                renderer.remove(asset.id());
                throw e;
            }
            String version = result.get(parent == null ? "currentVersionId" : "id").asText();
            upload.setAttribute("version.id",version);
            try {
                queue.queuePages(version, asset.pages().size());
            } catch (Exception e) {
                LOG.log(System.Logger.Level.ERROR, "OCR 投递失败 " + version, e);
                throw new ApiError(503, "ocr_queue", "文件已保存，解析投递失败。请从我的简历打开后重试失败页。");
            }
            ctx.status(201).json(result);
        } finally {
            upload.end();
            uploads.release();
        }
    }

    private void delete(Context ctx, Teams teams, String doc, String version) throws Exception {
        boolean failed = false;
        for (Version v : store.delete(user(ctx).id(), doc, version)) {
            try {
                teams.release(v);
            } catch (Exception e) {
                LOG.log(System.Logger.Level.ERROR, "清理已删除版本 " + v.id(), e);
                failed = true;
            }
        }
        if (failed) throw ApiError.conflict("记录已删除，但文件清理未完成，请刷新并联系管理员");
        ctx.status(204);
    }

    private void file(Context ctx) throws Exception {
        Version v = owned(ctx);
        String page = ctx.queryParam("pageNo");
        String file;
        String name;
        String type;
        boolean html = "html".equals(ctx.queryParam("format"));
        boolean attachment = "1".equals(ctx.queryParam("download"));
        if (page != null && !page.isEmpty()) {
            try {
                int no = Integer.parseInt(page);
                if (no < 1) throw new NumberFormatException();
                file = name = "page-" + no + ".png";
            } catch (NumberFormatException e) {
                throw new ApiError(400, "invalid_page", "页码无效");
            }
            type = "image/png";
        } else if (!html &&
                (Renderer.isPhoto(v.originalName()) || "1".equals(ctx.queryParam("original")))) {
            if (!"upload".equals(v.source())) throw new ApiError(404, "no_original", "该版本没有上传原件");
            name = v.originalName();
            file = "resume" + Renderer.extension(name);
            type = ctx.req().getServletContext().getMimeType(file);
            if (type == null) type = "application/octet-stream";
            attachment = true;
        } else {
            if (html) {
                if (!"ai".equals(v.source())) throw new ApiError(404, "no_html", "仅 AI 改稿提供 HTML");
                ctx.header("Content-Security-Policy", "sandbox; default-src 'none'");
                attachment = true;
            }
            String ext = html ? ".html" : ".pdf";
            file = "resume" + ext;
            type = html ? "text/html; charset=utf-8" : "application/pdf";
            name = "resume-v" + v.versionNo() + ext;
        }
        serve(ctx, renderer.path(v.storageKey()).resolve(file), name, type, attachment);
    }

    private static void serve(Context ctx, Path path, String name, String type, boolean attachment) throws IOException {
        if (!Files.isRegularFile(path)) throw ApiError.notFound();
        String disposition = attachment ? "attachment" : "inline";
        String encoded = URLEncoder.encode(name, UTF_8).replace("+", "%20");
        String filename = name.equals(encoded) ? "filename=" + name : "filename*=utf-8''" + encoded;
        ctx.header("Content-Disposition", disposition + "; " + filename)
                .header("Cache-Control", "private, max-age=0, must-revalidate")
                .header("Accept-Ranges", "bytes");
        long modified = Files.getLastModifiedTime(path).toMillis();
        ctx.res().setDateHeader("Last-Modified", modified);
        if (ctx.res().getHeader("Last-Modified").equals(ctx.header("If-Modified-Since"))) {
            ctx.status(304);
            return;
        }
        ctx.contentType(type);
        if (ctx.header("Range") != null) {
            long size = Files.size(path);
            var ranges = InclusiveByteRange.satisfiableRanges(ctx.req().getHeaders("Range"), size);
            if (ranges == null || ranges.isEmpty()) {
                ctx.status(416).header("Content-Range", InclusiveByteRange.to416HeaderRangeString(size));
                return;
            }
            if (ranges.size() == 1) {
                var range = ranges.get(0);
                ctx.status(206).header("Content-Range", range.toHeaderRangeString(size));
                try (var in = Files.newInputStream(path)) {
                    in.skipNBytes(range.getFirst());
                    ctx.result(in.readNBytes(Math.toIntExact(range.getSize())));
                }
                return;
            }
        }
        ctx.result(Files.newInputStream(path));
    }
}
