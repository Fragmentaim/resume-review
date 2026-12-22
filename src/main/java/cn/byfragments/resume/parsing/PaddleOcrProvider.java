package cn.byfragments.resume.parsing;

import static cn.byfragments.resume.common.Api.JSON;

import com.fasterxml.jackson.databind.JsonNode;

import org.springframework.core.io.FileSystemResource;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.http.client.MultipartBodyBuilder;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

public final class PaddleOcrProvider implements OcrProvider {
    private final String jobs;
    private final HttpClient http = HttpClient.newHttpClient();
    private final RestClient client;
    private final OcrTiming timing;
    private final String token;

    public PaddleOcrProvider(String token, OcrTiming timing) {
        this(token, timing, "https://paddleocr.aistudio-app.com/api/v2/ocr/jobs");
    }

    PaddleOcrProvider(String token, OcrTiming timing, String jobs) {
        this.jobs = jobs;
        this.timing = timing;
        this.client = RestClient.builder().requestFactory(factory(timing.requestTimeout())).build();
        if (token == null || token.isBlank()) throw new IllegalArgumentException("请配置 PADDLEOCR_ACCESS_TOKEN");
        this.token = token.strip();
    }

    @Override
    public String submit(Path file, boolean photo, Instant deadline) throws IOException, InterruptedException {
        String options = JSON.writeValueAsString(Map.of(
                "useDocOrientationClassify", photo, "useDocUnwarping", false, "useLayoutDeform", photo,
                "useLayoutDetection", true, "layoutShapeMode", "quad", "layoutUnclipRatio", 1.0,
                "returnMarkdownImages", false, "visualize", false));
        var form = new MultipartBodyBuilder();
        form.part("model", "PaddleOCR-VL-1.8");
        form.part("optionalPayload", options);
        form.part("file", new FileSystemResource(file), MediaType.APPLICATION_OCTET_STREAM).filename("page.png");
        String id = job(client(deadline).post().uri(jobs).body(form.build())).path("jobId").asText("");
        if (id.isEmpty()) throw new IOException("OCR 未返回任务编号");
        return id;
    }

    @Override
    public Result await(String id, int page, Instant deadline) throws IOException, InterruptedException {
        while (true) {
            var data = job(client(deadline).get().uri(jobs + "/{id}", id));
            switch (data.path("state").asText()) {
                case "done" -> {
                    String link = data.path("resultUrl").path("jsonUrl").asText();
                    if (!link.startsWith("https://")) throw new IOException("无效的 OCR 结果地址");
                    var doc = request(client(deadline).get().uri(URI.create(link)));
                    var pages = doc.path("result").path("layoutParsingResults");
                    if (pages.size() != 1) throw new IOException("OCR 返回的页数异常");
                    return normalize(pages.path(0).path("prunedResult"), page);
                }
                case "pending", "running" -> Thread.sleep(Math.min(timing.pollInterval().toMillis(), remaining(deadline)));
                case "failed" -> throw new IOException("飞桨解析任务失败");
                default -> throw new IOException("OCR 返回了未知的任务状态");
            }
        }
    }

    private JdkClientHttpRequestFactory factory(Duration timeout) {
        var factory = new JdkClientHttpRequestFactory(http);
        factory.setReadTimeout(timeout);
        return factory;
    }

    private long remaining(Instant deadline) throws Temporary {
        long ms = Duration.between(Instant.now(), deadline).toMillis();
        if (ms <= 0) throw new Temporary("OCR 超时");
        return ms;
    }

    private RestClient client(Instant deadline) throws Temporary {
        long ms = remaining(deadline);
        if (ms >= timing.requestTimeout().toMillis()) return client;
        return client.mutate().requestFactory(factory(Duration.ofMillis(ms))).build();
    }

    private JsonNode job(RestClient.RequestHeadersSpec<?> req) throws IOException, InterruptedException {
        var data = request(req.headers(headers -> headers.setBearerAuth(token)));
        int code = data.path("code").asInt();
        if (code != 0) throw new IOException("飞桨任务错误码 " + code);
        return data.path("data");
    }

    private JsonNode request(RestClient.RequestHeadersSpec<?> req) throws IOException, InterruptedException {
        ResponseEntity<byte[]> response;
        try {
            response = req.exchange((request, res) -> new ResponseEntity<>(res.getBody().readAllBytes(), res.getStatusCode()));
        } catch (ResourceAccessException ex) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException("OCR 请求中断");
            throw new Temporary("OCR 网络请求失败", ex);
        }
        int status = response.getStatusCode().value();
        if (status >= 500 || status == 408 || status == 429) throw new Temporary("OCR HTTP " + status);
        if (!response.getStatusCode().is2xxSuccessful()) throw new IOException("飞桨请求失败 HTTP " + status);
        return JSON.readTree(response.getBody());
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
