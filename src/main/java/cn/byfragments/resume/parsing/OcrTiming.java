package cn.byfragments.resume.parsing;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

@ConfigurationProperties("ocr")
public record OcrTiming(Duration attemptTimeout, Duration requestTimeout, Duration pollInterval) {}
