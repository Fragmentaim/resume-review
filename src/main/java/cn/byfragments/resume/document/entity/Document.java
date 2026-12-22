package cn.byfragments.resume.document.entity;

import com.baomidou.mybatisplus.annotation.TableName;

import java.time.Instant;
import java.util.UUID;

@TableName("resume_documents")
public record Document(UUID id, String title, UUID currentVersionId, Instant createdAt, Instant updatedAt) {}
