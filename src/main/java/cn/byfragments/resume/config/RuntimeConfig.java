package cn.byfragments.resume.config;

import cn.byfragments.resume.common.Api;
import cn.byfragments.resume.parsing.OcrProvider;
import cn.byfragments.resume.parsing.PaddleOcrProvider;
import cn.byfragments.resume.render.Renderer;

import com.fasterxml.jackson.databind.ObjectMapper;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.io.IOException;
import java.nio.file.Path;

@Configuration(proxyBeanMethods = false)
class RuntimeConfig {
    @Bean ObjectMapper objectMapper() { return Api.JSON; }
    @Bean Path dataDirectory(@Value("${DATA_DIR:data}") Path root) { return root; }
    @Bean Renderer renderer(Path root, @Value("${CHROME_PATH:}") String chrome) throws IOException {
        return new Renderer(root,chrome);
    }
    @Bean OcrProvider paddle(@Value("${PADDLEOCR_ACCESS_TOKEN}") String token) { return new PaddleOcrProvider(token); }
}
