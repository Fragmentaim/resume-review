package cn.byfragments.resume.config;

import cn.byfragments.resume.common.Api;
import cn.byfragments.resume.parsing.OcrProvider;
import cn.byfragments.resume.parsing.OcrTiming;
import cn.byfragments.resume.parsing.PaddleOcrProvider;
import cn.byfragments.resume.render.Renderer;

import com.baomidou.mybatisplus.annotation.DbType;
import com.baomidou.mybatisplus.extension.plugins.MybatisPlusInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.PaginationInnerInterceptor;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.io.IOException;
import java.nio.file.Path;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(OcrTiming.class)
class RuntimeConfig {
    @Bean
    MybatisPlusInterceptor mybatisPlusInterceptor() {
        var interceptor = new MybatisPlusInterceptor();
        interceptor.addInnerInterceptor(new PaginationInnerInterceptor(DbType.POSTGRE_SQL));
        return interceptor;
    }

    @Bean ObjectMapper objectMapper() { return Api.JSON; }
    @Bean Path dataDirectory(@Value("${DATA_DIR:data}") Path root) { return root; }
    @Bean Renderer renderer(Path root, @Value("${CHROME_PATH:}") String chrome) throws IOException {
        return new Renderer(root,chrome);
    }
    @Bean OcrProvider paddle(@Value("${PADDLEOCR_ACCESS_TOKEN}") String token, OcrTiming timing) {
        return new PaddleOcrProvider(token, timing);
    }
}
