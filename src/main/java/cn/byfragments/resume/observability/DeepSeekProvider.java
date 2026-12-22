package cn.byfragments.resume.observability;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.net.URI;

@Component
final class DeepSeekProvider implements ModelProvider {
    private final RestClient client;

    DeepSeekProvider(@Value("${deepseek.url}") URI base, @Value("${deepseek.api-key}") String key,
                     @Value("${deepseek.anthropic-version}") String version) {
        if (!"https".equals(base.getScheme()) || base.getHost() == null || key.isBlank())
            throw new IllegalArgumentException("需要配置团队模型服务 HTTPS 地址与凭据");

        client = RestClient.builder().baseUrl(base)
                .defaultHeader(HttpHeaders.AUTHORIZATION, "Bearer " + key)
                .defaultHeader("Anthropic-Version", version)
                .build();
    }

    @Override
    public ClientHttpResponse send(String path, byte[] body) {
        return client.post().uri(path).contentType(MediaType.APPLICATION_JSON).body(body)
                .exchangeForRequiredValue((request, response) -> response, false);
    }
}
