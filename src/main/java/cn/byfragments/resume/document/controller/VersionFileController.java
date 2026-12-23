package cn.byfragments.resume.document.controller;

import static java.nio.charset.StandardCharsets.UTF_8;

import cn.byfragments.resume.account.User;
import cn.byfragments.resume.common.ApiError;
import cn.byfragments.resume.document.entity.Version;
import cn.byfragments.resume.document.service.DocumentService;
import cn.byfragments.resume.render.Renderer;

import jakarta.validation.constraints.Positive;

import org.springframework.core.io.FileSystemResource;
import org.springframework.http.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.io.IOException;
import java.nio.file.Files;
import java.util.UUID;

@RestController
@RequestMapping("/api/versions/{id}")
record VersionFileController(DocumentService store, Renderer renderer) {
    @GetMapping("/pages/{page}")
    ResponseEntity<FileSystemResource> page(@AuthenticationPrincipal User user, @PathVariable UUID id,
                                            @PathVariable @Positive int page) throws IOException {
        return send(store.version(user.id(), id), "page-" + page + ".png", ResponseEntity.ok().contentType(MediaType.IMAGE_PNG));
    }

    @GetMapping("/pdf")
    ResponseEntity<FileSystemResource> pdf(@AuthenticationPrincipal User user, @PathVariable UUID id) throws IOException {
        return send(store.version(user.id(), id), "resume.pdf", ResponseEntity.ok().contentType(MediaType.APPLICATION_PDF));
    }

    @GetMapping("/html")
    ResponseEntity<FileSystemResource> html(@AuthenticationPrincipal User user, @PathVariable UUID id) throws IOException {
        var version = store.version(user.id(), id);
        if (!"ai".equals(version.source())) throw new ApiError(404, "no_html", "仅 AI 改稿提供 HTML");
        var response = attachment("resume-v" + version.versionNo() + ".html")
                .contentType(new MediaType(MediaType.TEXT_HTML, UTF_8))
                .header("Content-Security-Policy", "sandbox; default-src 'none'");
        return send(version, "resume.html", response);
    }

    @GetMapping("/original")
    ResponseEntity<FileSystemResource> original(@AuthenticationPrincipal User user, @PathVariable UUID id) throws IOException {
        var version = store.version(user.id(), id);
        if (!"upload".equals(version.source())) throw new ApiError(404, "no_original", "该版本没有上传原件");
        String name = version.originalName();
        var type = MediaTypeFactory.getMediaType(name).orElse(MediaType.APPLICATION_OCTET_STREAM);
        return send(version, "resume" + Renderer.extension(name), attachment(name).contentType(type));
    }

    private static ResponseEntity.BodyBuilder attachment(String name) {
        var disposition = ContentDisposition.attachment().filename(name, UTF_8).build();
        return ResponseEntity.ok().headers(headers -> headers.setContentDisposition(disposition));
    }

    private ResponseEntity<FileSystemResource> send(Version version, String file,
                                                    ResponseEntity.BodyBuilder response) throws IOException {
        var path = renderer.path(version.storageKey()).resolve(file);
        if (!Files.isRegularFile(path)) throw ApiError.notFound();
        return response.lastModified(Files.getLastModifiedTime(path).toMillis())
                .header(HttpHeaders.CACHE_CONTROL, "private, max-age=0, must-revalidate")
                .body(new FileSystemResource(path));
    }
}
