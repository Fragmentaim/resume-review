package cn.byfragments.resume.workspace;

import static java.nio.charset.StandardCharsets.UTF_8;

import cn.byfragments.resume.common.ApiError;
import cn.byfragments.resume.document.Version;
import cn.byfragments.resume.render.Renderer;

import jakarta.validation.constraints.Positive;

import org.springframework.core.io.FileSystemResource;
import org.springframework.http.ContentDisposition;
import org.springframework.http.MediaType;
import org.springframework.http.MediaTypeFactory;
import org.springframework.http.ResponseEntity;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

record FileRequest(@Positive(message = "invalid_page") Integer pageNo, String format, String original, String download) {
    ResponseEntity<FileSystemResource> serve(Version version, Path dir) throws IOException {
        boolean attachment = "1".equals(download);
        if (pageNo != null) {
            String page = "page-" + pageNo + ".png";
            return send(dir.resolve(page), page, attachment);
        }
        String name = "resume-v" + version.versionNo();
        if ("html".equals(format)) {
            if (!"ai".equals(version.source())) throw new ApiError(404, "no_html", "仅 AI 改稿提供 HTML");
            return send(dir.resolve("resume.html"), name + ".html", true);
        }
        if ("1".equals(original) || Renderer.isPhoto(version.originalName())) {
            if (!"upload".equals(version.source())) throw new ApiError(404, "no_original", "该版本没有上传原件");
            return send(dir.resolve("resume" + Renderer.extension(version.originalName())), version.originalName(), true);
        }
        return send(dir.resolve("resume.pdf"), name + ".pdf", attachment);
    }

    private static ResponseEntity<FileSystemResource> send(Path path, String name, boolean attachment) throws IOException {
        if (!Files.isRegularFile(path)) throw ApiError.notFound();
        var resource = new FileSystemResource(path);
        var disposition = attachment ? ContentDisposition.attachment() : ContentDisposition.inline();
        var response = ResponseEntity.ok()
                .lastModified(resource.lastModified())
                .header("Cache-Control", "private, max-age=0, must-revalidate")
                .headers(headers -> headers.setContentDisposition(disposition.filename(name, UTF_8).build()));
        if (name.endsWith(".html")) {
            response.contentType(new MediaType(MediaType.TEXT_HTML, UTF_8))
                    .header("Content-Security-Policy", "sandbox; default-src 'none'");
        } else {
            response.contentType(MediaTypeFactory.getMediaType(resource).orElse(MediaType.APPLICATION_OCTET_STREAM));
        }
        return response.body(resource);
    }
}
