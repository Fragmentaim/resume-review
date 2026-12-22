package cn.byfragments.resume.account;

import com.baomidou.mybatisplus.annotation.TableName;

import java.time.Instant;
import java.util.UUID;

@TableName("users")
public record User(UUID id, String email, String role, boolean enabled, Instant createdAt) {}
