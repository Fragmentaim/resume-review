package cn.byfragments.resume.document.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonInclude;

import java.time.Instant;
import java.util.UUID;

@TableName("resume_versions")
public record Version(UUID id, UUID documentId, @JsonIgnore String storageKey,
               @JsonInclude(JsonInclude.Include.NON_EMPTY) String originalName,
               String source, int versionNo,
               @JsonInclude(JsonInclude.Include.NON_NULL) UUID parentVersionId,
               String name, Instant createdAt) {}
