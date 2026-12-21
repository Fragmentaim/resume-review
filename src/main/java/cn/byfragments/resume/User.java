package cn.byfragments.resume;

import java.time.Instant;

record User(String id, String email, String role, boolean enabled, Instant createdAt) {}
