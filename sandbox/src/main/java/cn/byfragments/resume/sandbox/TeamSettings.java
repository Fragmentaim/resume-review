package cn.byfragments.resume.sandbox;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;
import java.util.UUID;

@ConfigurationProperties("team")
record TeamSettings(UUID token, String gateway, Duration idleTimeout, String model, String smallModel,
                    String effort, int maxOutputTokens, int compactWindow) {
    TeamSettings {
        if (token == null)
            throw new IllegalArgumentException("缺少沙箱凭据 TEAM_TOKEN");
    }
}
