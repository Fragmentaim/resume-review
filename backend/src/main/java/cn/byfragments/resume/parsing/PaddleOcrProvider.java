package cn.byfragments.resume.parsing;

import static cn.byfragments.resume.common.Api.JSON;

import com.fasterxml.jackson.databind.JsonNode;

import org.springframework.core.io.FileSystemResource;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.http.client.MultipartBodyBuilder;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

@Component
public final class PaddleOcrProvider implements OcrProvider {
    private final OcrProperties config;
    private final RestClient client;

    public PaddleOcrProvider(OcrProperties config) {
        this.config = config;
        var factory = new JdkClientHttpRequestFactory();
        factory.setReadTimeout(config.requestTimeout());
        var json = new MappingJackson2HttpMessageConverter(JSON);
        json.setSupportedMediaTypes(List.of(MediaType.APPLICATION_OCTET_STREAM, MediaType.TEXT_PLAIN));
        client = RestClient.builder().baseUrl(config.url()).requestFactory(factory)
                .messageConverters(converters -> converters.add(json))
                .defaultStatusHandler(HttpStatusCode::is3xxRedirection, (req, res) -> {
                    throw new RestClientException("OCR HTTP " + res.getStatusCode().value());
                }).build();
    }

    @Override
    public String submit(Path file, boolean photo, Instant deadline) throws IOException, InterruptedException {
        String options = JSON.writeValueAsString(Map.of(
                "useDocOrientationClassify", photo, "useDocUnwarping", false, "useLayoutDeform", photo,
                "useLayoutDetection", true, "layoutShapeMode", "quad", "layoutUnclipRatio", 1.0,
                "returnMarkdownImages", false, "visualize", false));
        var form = new MultipartBodyBuilder();
        form.part("model", config.model());
        form.part("optionalPayload", options);
        form.part("file", new FileSystemResource(file), MediaType.APPLICATION_OCTET_STREAM).filename("page.png");
        String id = job(client.post().body(form.build()), deadline).path("jobId").asText("");
        if (id.isEmpty()) throw new IOException("OCR 未返回任务编号");
        return id;
    }

    @Override
    public Result await(String id, int page, Instant deadline) throws IOException, InterruptedException {
        while (true) {
            var data = job(client.get().uri("/{id}", id), deadline);
            switch (data.path("state").asText()) {
                case "done" -> {
                    String link = data.path("resultUrl").path("jsonUrl").asText();
                    if (!link.startsWith("https://")) throw new IOException("无效的 OCR 结果地址");
                    var doc = request(client.get().uri(URI.create(link)), deadline);
                    var pages = doc.path("result").path("layoutParsingResults");
                    if (pages.size() != 1) throw new IOException("OCR 返回的页数异常");
                    return normalize(pages.path(0).path("prunedResult"), page);
                }
                case "pending", "running" -> {
                    long left = Duration.between(Instant.now(), deadline).toMillis();
                    if (left > 0) Thread.sleep(Math.min(config.pollInterval().toMillis(), left));
                }
                case "failed" -> throw new IOException("飞桨解析任务失败");
                default -> throw new IOException("OCR 返回了未知的任务状态");
            }
        }
    }

    private JsonNode job(RestClient.RequestHeadersSpec<?> req, Instant deadline) throws IOException, InterruptedException {
        var data = request(req.headers(headers -> headers.setBearerAuth(config.token())), deadline);
        int code = data.path("code").asInt();
        if (code != 0) throw new IOException("飞桨任务错误码 " + code);
        return data.path("data");
    }

    private JsonNode request(RestClient.RequestHeadersSpec<?> req, Instant deadline) throws IOException, InterruptedException {
        if (!Instant.now().isBefore(deadline)) throw new Temporary("OCR 超时");
        try {
            var body = req.retrieve().body(JsonNode.class);
            if (body == null) throw new IOException("OCR 返回空响应");
            return body;
        } catch (ResourceAccessException ex) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException("OCR 请求中断");
            throw new Temporary("OCR 网络请求失败", ex);
        } catch (RestClientResponseException ex) {
            int status = ex.getStatusCode().value();
            if (status >= 500 || status == 408 || status == 429) throw new Temporary("OCR HTTP " + status, ex);
            throw new IOException("飞桨请求失败 HTTP " + status, ex);
        }
    }

    static Result normalize(JsonNode data, int page) throws IOException {
        int width = data.path("width").asInt(), height = data.path("height").asInt();
        var entries = data.path("parsing_res_list");
        if (width <= 0 || height <= 0 || !entries.isArray()) throw new IOException("OCR 缺少页面尺寸或段落列表");
        List<Block> blocks = new ArrayList<>();
        for (int i = 0; i < entries.size(); i++) {
            var item = entries.get(i);
            String text = item.path("block_content").asText("").strip();
            if (text.isEmpty()) continue;
            var points = item.path("block_quad");
            if (points.size() != 4) throw new IOException("OCR 第 " + (i + 1) + " 块缺少四边形坐标");
            double[][] quad = new double[4][2];
            for (int j = 0; j < 4; j++) {
                quad[j][0] = fraction(points.path(j).path(0).asDouble(), width);
                quad[j][1] = fraction(points.path(j).path(1).asDouble(), height);
            }
            Integer order = item.hasNonNull("block_order") ? item.get("block_order").asInt() : null;
            blocks.add(new Block("P%d-B%02d".formatted(page, i + 1), item.path("block_label").asText(""), text, order, quad));
        }
        return new Result(data.path("doc_preprocessor_res").path("angle").asInt(), blocks);
    }

    private static double fraction(double value, int size) {
        return Math.round(Math.min(1, Math.max(0, value / size)) * 1e6) / 1e6;
    }
}
