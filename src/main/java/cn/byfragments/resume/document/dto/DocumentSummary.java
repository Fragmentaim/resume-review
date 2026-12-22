package cn.byfragments.resume.document.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.time.Instant;
import java.util.UUID;

public record DocumentSummary(UUID id, String title, UUID currentVersionId, Instant createdAt,
                       Instant updatedAt, @JsonInclude(JsonInclude.Include.NON_NULL) Integer versionCount) implements UploadResult {
    @Override public String uploadedVersionId() { return currentVersionId.toString(); }
}
