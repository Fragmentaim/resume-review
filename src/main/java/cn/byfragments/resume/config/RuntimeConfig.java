package cn.byfragments.resume.config;

import cn.byfragments.resume.common.Api;
import cn.byfragments.resume.parsing.OcrProvider;
import cn.byfragments.resume.parsing.PaddleOcrProvider;
import cn.byfragments.resume.render.Renderer;

import com.fasterxml.jackson.databind.ObjectMapper;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.jdbc.JdbcConnectionDetails;
import org.springframework.boot.web.server.WebServerFactoryCustomizer;
import org.springframework.boot.web.servlet.server.ConfigurableServletWebServerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.io.IOException;
import java.net.InetAddress;
import java.net.URI;
import java.nio.file.Path;

@Configuration(proxyBeanMethods = false)
class RuntimeConfig {
    @Bean
    WebServerFactoryCustomizer<ConfigurableServletWebServerFactory> http(
            @Value("${HTTP_ADDR:127.0.0.1:8080}") String address) throws IOException {
        URI uri = URI.create("http://" + address);
        InetAddress host = InetAddress.getByName(uri.getHost());
        return server -> {
            server.setAddress(host);
            server.setPort(uri.getPort());
        };
    }

    @Bean
    JdbcConnectionDetails database(@Value("${DATABASE_URL}") URI uri) {
        String[] credentials = uri.getUserInfo() == null ? new String[]{null} : uri.getUserInfo().split(":",2);
        String url = "jdbc:postgresql://" + uri.getRawAuthority().replaceFirst("^.*@", "") + uri.getRawPath()
                + (uri.getRawQuery() == null ? "" : "?" + uri.getRawQuery());
        return new JdbcConnectionDetails() {
            public String getJdbcUrl() { return url; }
            public String getUsername() { return credentials[0]; }
            public String getPassword() { return credentials.length == 2 ? credentials[1] : null; }
        };
    }

    @Bean ObjectMapper objectMapper() { return Api.JSON; }
    @Bean Path dataDirectory(@Value("${DATA_DIR:data}") Path root) { return root; }
    @Bean Renderer renderer(Path root, @Value("${CHROME_PATH:}") String chrome) throws IOException {
        return new Renderer(root,chrome);
    }
    @Bean OcrProvider paddle(@Value("${PADDLEOCR_ACCESS_TOKEN}") String token) { return new PaddleOcrProvider(token); }
}
