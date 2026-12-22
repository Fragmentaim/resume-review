package cn.byfragments.resume.account;

import com.baomidou.mybatisplus.annotation.TableName;
import com.fasterxml.jackson.annotation.JsonIgnore;

import org.springframework.security.core.AuthenticatedPrincipal;

import java.io.Serializable;
import java.time.Instant;
import java.util.UUID;

@TableName("users")
public record User(UUID id, String email, String role, boolean enabled, Instant createdAt)
        implements AuthenticatedPrincipal, Serializable {
    @Override
    @JsonIgnore
    public String getName() {
        return id.toString();
    }
}
