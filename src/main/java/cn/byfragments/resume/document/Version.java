package cn.byfragments.resume.document;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonInclude;

import java.time.Instant;
import java.util.UUID;

public record Version(UUID id, UUID documentId, @JsonIgnore String storageKey,
               @JsonInclude(JsonInclude.Include.NON_EMPTY) String originalName,
               String source, int versionNo,
               @JsonInclude(JsonInclude.Include.NON_NULL) UUID parentVersionId,
               String name, Instant createdAt) {
    boolean shouldSelectChild(String childSource, UUID currentVersion) {
        return !"ai".equals(childSource) || id.equals(currentVersion);
    }
}
