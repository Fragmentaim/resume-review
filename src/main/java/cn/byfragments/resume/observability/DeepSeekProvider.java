package cn.byfragments.resume.observability;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

@Component
final class DeepSeekProvider implements ModelProvider {
    private final HttpClient http = HttpClient.newHttpClient();
    private final String base;
    private final String key;

    DeepSeekProvider(@Value("${TEAM_MODEL_URL:https://api.deepseek.com/anthropic}") String base,
                     @Value("${MODEL_API_KEY}") String key) {
        var uri = URI.create(base);
        if (!"https".equals(uri.getScheme()) || uri.getHost() == null || key.isBlank())
            throw new IllegalArgumentException("需要配置团队模型服务 HTTPS 地址与凭据");
        this.base = base.replaceFirst("/+$", "");
        this.key = key;
    }

    @Override
    public Response send(String path, byte[] body) throws IOException, InterruptedException {
        var request = HttpRequest.newBuilder(URI.create(base + path))
                .header("Authorization", "Bearer " + key)
                .header("Anthropic-Version", "2023-06-01")
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofByteArray(body)).build();
        var response = http.send(request, HttpResponse.BodyHandlers.ofInputStream());
        return new Response(response.statusCode(), response.headers().firstValue("content-type")
                .orElse("application/json"), response.body());
    }
}
