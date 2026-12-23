package cn.byfragments.resume.config;

import cn.byfragments.resume.common.Api;
import cn.byfragments.resume.parsing.OcrProperties;
import cn.byfragments.resume.render.Renderer;

import com.baomidou.mybatisplus.annotation.DbType;
import com.baomidou.mybatisplus.autoconfigure.ConfigurationCustomizer;
import com.baomidou.mybatisplus.extension.plugins.MybatisPlusInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.PaginationInnerInterceptor;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.apache.ibatis.type.ObjectTypeHandler;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.io.IOException;
import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.Semaphore;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(OcrProperties.class)
class RuntimeConfig {
    @Bean ConfigurationCustomizer uuidMapping() {
        return config -> config.getTypeHandlerRegistry().register(UUID.class, ObjectTypeHandler.class);
    }

    @Bean
    MybatisPlusInterceptor mybatisPlusInterceptor() {
        var interceptor = new MybatisPlusInterceptor();
        interceptor.addInnerInterceptor(new PaginationInnerInterceptor(DbType.POSTGRE_SQL));
        return interceptor;
    }

    @Bean Semaphore uploads(@Value("${document.render-concurrency}") int limit) {
        return new Semaphore(limit);
    }

    @Bean ObjectMapper objectMapper() { return Api.JSON; }
    @Bean Path dataDirectory(@Value("${DATA_DIR:data}") Path root) { return root; }
    @Bean Renderer renderer(Path root, @Value("${CHROME_PATH:}") String chrome) throws IOException {
        return new Renderer(root,chrome);
    }
}
