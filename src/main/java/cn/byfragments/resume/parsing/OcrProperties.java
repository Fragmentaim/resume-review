package cn.byfragments.resume.parsing;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

@ConfigurationProperties("ocr")
public record OcrProperties(String url, String model, String token,
                            Duration attemptTimeout, Duration requestTimeout, Duration pollInterval) {
    public OcrProperties {
        if (token == null || token.isBlank()) throw new IllegalArgumentException("请配置 PADDLEOCR_ACCESS_TOKEN");
        token = token.strip();
    }
}
