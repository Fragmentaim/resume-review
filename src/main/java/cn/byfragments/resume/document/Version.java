package cn.byfragments.resume.document;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonInclude;

import java.time.Instant;

public record Version(String id, String documentId, @JsonIgnore String storageKey,
               @JsonInclude(JsonInclude.Include.NON_EMPTY) String originalName,
               String source, int versionNo,
               @JsonInclude(JsonInclude.Include.NON_NULL) String parentVersionId,
               String name, Instant createdAt) {
    boolean shouldSelectChild(String childSource, String currentVersion) {
        return !"ai".equals(childSource) || id.equals(currentVersion);
    }
}
