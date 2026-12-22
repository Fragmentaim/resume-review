package cn.byfragments.resume.workspace;

import static org.springframework.http.HttpStatus.*;
import static org.springframework.http.MediaType.MULTIPART_FORM_DATA_VALUE;

import cn.byfragments.resume.account.User;
import cn.byfragments.resume.document.DocumentDetail;
import cn.byfragments.resume.document.DocumentService;
import cn.byfragments.resume.document.DocumentSummary;
import cn.byfragments.resume.document.UploadResult;
import cn.byfragments.resume.render.Renderer;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;

import org.springframework.core.io.FileSystemResource;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api")
record DocumentController(DocumentService store, DocumentWorkflow workflow, Renderer renderer) {
    record DocumentTitle(@NotNull(message = "missing_title") String title) {}
    record VersionName(@NotNull(message = "missing_name") String name) {}

    @GetMapping("/documents")
    List<DocumentSummary> summaries(@AuthenticationPrincipal User user) {
        return store.summaries(user.id());
    }

    @GetMapping("/documents/{id}")
    DocumentDetail detail(@AuthenticationPrincipal User user, @PathVariable UUID id) {
        return store.detail(user.id(), id.toString());
    }

    @PostMapping(value = "/documents", consumes = MULTIPART_FORM_DATA_VALUE)
    @ResponseStatus(CREATED)
    UploadResult upload(@AuthenticationPrincipal User user, @RequestParam MultipartFile file,
                        @RequestParam(required = false) String title) throws Exception {
        return workflow.upload(user.id(), null, file, title);
    }

    @PostMapping(value = "/documents/{id}/versions", consumes = MULTIPART_FORM_DATA_VALUE)
    @ResponseStatus(CREATED)
    UploadResult append(@AuthenticationPrincipal User user, @PathVariable UUID id, @RequestParam MultipartFile file,
                        @RequestParam(required = false) UUID parentVersionId) throws Exception {
        var parent = store.parent(user.id(), id, parentVersionId);
        return workflow.upload(user.id(), parent, file, null);
    }

    @PatchMapping("/documents/{id}")
    @ResponseStatus(NO_CONTENT)
    void renameDocument(@AuthenticationPrincipal User user, @PathVariable UUID id, @Valid @RequestBody DocumentTitle body) {
        store.renameDocument(user.id(), id, body.title().strip());
    }

    @DeleteMapping("/documents/{id}")
    @ResponseStatus(NO_CONTENT)
    void deleteDocument(@AuthenticationPrincipal User user, @PathVariable UUID id) {
        workflow.delete(user.id(), id.toString(), null);
    }

    @DeleteMapping("/versions/{id}")
    @ResponseStatus(NO_CONTENT)
    void deleteVersion(@AuthenticationPrincipal User user, @PathVariable UUID id) {
        workflow.delete(user.id(), null, id.toString());
    }

    @PutMapping("/versions/{id}/selection")
    @ResponseStatus(NO_CONTENT)
    void select(@AuthenticationPrincipal User user, @PathVariable String id) {
        store.select(user.id(), id);
    }

    @PatchMapping("/versions/{id}")
    @ResponseStatus(NO_CONTENT)
    void renameVersion(@AuthenticationPrincipal User user, @PathVariable UUID id, @Valid @RequestBody VersionName body) {
        store.renameVersion(user.id(), id, body.name().strip());
    }

    @GetMapping("/versions/{id}/file")
    ResponseEntity<FileSystemResource> file(@AuthenticationPrincipal User user, @PathVariable String id,
                                            @Valid @ModelAttribute FileRequest request) throws IOException {
        var version = store.version(user.id(), id);
        return request.serve(version, renderer.path(version.storageKey()));
    }
}
