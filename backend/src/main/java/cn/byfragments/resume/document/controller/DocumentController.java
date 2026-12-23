package cn.byfragments.resume.document.controller;

import static org.springframework.http.HttpStatus.*;
import static org.springframework.http.MediaType.MULTIPART_FORM_DATA_VALUE;

import cn.byfragments.resume.account.User;
import cn.byfragments.resume.document.dto.DocumentDetail;
import cn.byfragments.resume.document.dto.DocumentSummary;
import cn.byfragments.resume.document.dto.UploadResult;
import cn.byfragments.resume.document.service.DocumentService;
import cn.byfragments.resume.document.service.DocumentWorkflow;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api")
record DocumentController(DocumentService store, DocumentWorkflow workflow) {
    record DocumentTitle(@NotNull(message = "missing_title") String title) {}
    record VersionName(@NotNull(message = "missing_name") String name) {}

    @GetMapping("/documents")
    List<DocumentSummary> summaries(@AuthenticationPrincipal User user) {
        return store.summaries(user.id());
    }

    @GetMapping("/documents/{id}")
    DocumentDetail detail(@AuthenticationPrincipal User user, @PathVariable UUID id) {
        return store.detail(user.id(), id);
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
        workflow.deleteDocument(user.id(), id);
    }

    @DeleteMapping("/versions/{id}")
    @ResponseStatus(NO_CONTENT)
    void deleteVersion(@AuthenticationPrincipal User user, @PathVariable UUID id) {
        workflow.deleteVersion(user.id(), id);
    }

    @PutMapping("/versions/{id}/selection")
    @ResponseStatus(NO_CONTENT)
    void select(@AuthenticationPrincipal User user, @PathVariable UUID id) {
        store.select(user.id(), id);
    }

    @PatchMapping("/versions/{id}")
    @ResponseStatus(NO_CONTENT)
    void renameVersion(@AuthenticationPrincipal User user, @PathVariable UUID id, @Valid @RequestBody VersionName body) {
        store.renameVersion(user.id(), id, body.name().strip());
    }
}
