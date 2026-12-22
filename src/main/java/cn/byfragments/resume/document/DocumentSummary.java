package cn.byfragments.resume.document;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.time.Instant;

public record DocumentSummary(String id, String title, String currentVersionId, Instant createdAt,
                       Instant updatedAt, @JsonInclude(JsonInclude.Include.NON_NULL) Integer versionCount) implements UploadResult {
    @Override public String uploadedVersionId() { return currentVersionId; }
}
