package cn.byfragments.resume.workspace;

import static org.springframework.http.HttpStatus.*;

import static java.nio.charset.StandardCharsets.UTF_8;

import cn.byfragments.resume.account.User;
import cn.byfragments.resume.common.Api;
import cn.byfragments.resume.common.ApiError;
import cn.byfragments.resume.document.DocumentDetail;
import cn.byfragments.resume.document.DocumentService;
import cn.byfragments.resume.document.DocumentSummary;
import cn.byfragments.resume.document.UploadResult;
import cn.byfragments.resume.document.Version;
import cn.byfragments.resume.render.Renderer;

import com.fasterxml.jackson.databind.JsonNode;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.core.io.FileSystemResource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.file.Files;
import java.util.List;

@RestController
@RequestMapping("/api")
record DocumentController(DocumentService store, DocumentWorkflow workflow, Renderer renderer) {
    @GetMapping("/documents")
    List<DocumentSummary> summaries(@AuthenticationPrincipal User user) {
        return store.summaries(user.id());
    }

    @GetMapping("/documents/{id}")
    DocumentDetail detail(@AuthenticationPrincipal User user, @PathVariable String id) {
        return store.detail(user.id(),Api.id(id));
    }

    @PatchMapping("/documents/{id}")
    @ResponseStatus(NO_CONTENT)
    void renameDocument(@AuthenticationPrincipal User user, @PathVariable String id, @RequestBody JsonNode body) {
        store.renameDocument(user.id(),Api.id(id),body.path("title").asText("").strip());
    }

    @DeleteMapping("/documents/{id}")
    @ResponseStatus(NO_CONTENT)
    void deleteDocument(@AuthenticationPrincipal User user, @PathVariable String id) {
        workflow.delete(user.id(),Api.id(id),null);
    }

    @DeleteMapping("/versions/{id}")
    @ResponseStatus(NO_CONTENT)
    void deleteVersion(@AuthenticationPrincipal User user, @PathVariable String id) {
        workflow.delete(user.id(),null,Api.id(id));
    }

    @PutMapping("/versions/{id}/selection")
    @ResponseStatus(NO_CONTENT)
    void select(@AuthenticationPrincipal User user, @PathVariable String id) {
        store.select(store.version(user.id(),id));
    }

    @PatchMapping("/versions/{id}")
    @ResponseStatus(NO_CONTENT)
    void renameVersion(@AuthenticationPrincipal User user, @PathVariable String id, @RequestBody JsonNode body) {
        store.renameVersion(store.version(user.id(),id),body.path("name").asText("").strip());
    }

    @PostMapping({"/documents","/documents/{id}/versions"})
    @ResponseStatus(CREATED)
    UploadResult upload(@AuthenticationPrincipal User user, @PathVariable(required=false) String id,
                  @RequestParam(required=false) MultipartFile file, @RequestParam(required=false) String title,
                  @RequestParam(required=false) String parentVersionId) throws Exception {
        if (file == null) throw new ApiError(400, "upload", "请上传简历文件");
        String owner = user.id();
        Version parent = id == null ? null : store.parent(owner, Api.id(id),
                parentVersionId == null || parentVersionId.isEmpty() ? null : Api.id(parentVersionId));
        return workflow.upload(owner, parent, file, title);
    }

    @GetMapping("/versions/{id}/file")
    ResponseEntity<FileSystemResource> file(@AuthenticationPrincipal User user, @PathVariable String id,
                                            HttpServletRequest request) throws IOException {
        Version v = store.version(user.id(),id);
        HttpHeaders headers = new HttpHeaders();
        String page = request.getParameter("pageNo");
        String file;
        String name;
        String type;
        boolean html = "html".equals(request.getParameter("format"));
        boolean attachment = "1".equals(request.getParameter("download"));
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
                (Renderer.isPhoto(v.originalName()) || "1".equals(request.getParameter("original")))) {
            if (!"upload".equals(v.source())) throw new ApiError(404, "no_original", "该版本没有上传原件");
            name = v.originalName();
            file = "resume" + Renderer.extension(name);
            type = request.getServletContext().getMimeType(file);
            if (type == null) type = "application/octet-stream";
            attachment = true;
        } else {
            if (html) {
                if (!"ai".equals(v.source())) throw new ApiError(404, "no_html", "仅 AI 改稿提供 HTML");
                headers.set("Content-Security-Policy", "sandbox; default-src 'none'");
                attachment = true;
            }
            String ext = html ? ".html" : ".pdf";
            file = "resume" + ext;
            type = html ? "text/html; charset=utf-8" : "application/pdf";
            name = "resume-v" + v.versionNo() + ext;
        }
        var path = renderer.path(v.storageKey()).resolve(file);
        if (!Files.isRegularFile(path)) throw ApiError.notFound();
        String disposition = attachment ? "attachment" : "inline";
        String encoded = URLEncoder.encode(name,UTF_8).replace("+", "%20");
        String filename = name.equals(encoded) ? "filename=" + name : "filename*=utf-8''" + encoded;
        headers.set(HttpHeaders.CONTENT_TYPE,type);
        headers.set(HttpHeaders.CONTENT_DISPOSITION,disposition + "; " + filename);
        headers.setCacheControl("private, max-age=0, must-revalidate");
        headers.setLastModified(Files.getLastModifiedTime(path).toMillis());
        return ResponseEntity.ok().headers(headers).body(new FileSystemResource(path));
    }
}
