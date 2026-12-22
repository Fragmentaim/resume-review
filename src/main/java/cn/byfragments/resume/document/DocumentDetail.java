package cn.byfragments.resume.document;

import com.fasterxml.jackson.annotation.JsonUnwrapped;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record DocumentDetail(@JsonUnwrapped Document document, List<SavedVersion> versions) {
    public record Document(UUID id, String title, UUID currentVersionId, Instant createdAt, Instant updatedAt) {}
}
