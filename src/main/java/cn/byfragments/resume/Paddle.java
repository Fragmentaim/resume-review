package cn.byfragments.resume;

import static cn.byfragments.resume.Api.JSON;

import com.fasterxml.jackson.databind.JsonNode;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

final class Paddle {
    record Block(String id, String label, String text, Integer order, double[][] quad) {}
    record Result(int angle, List<Block> blocks) {}
    static class Temporary extends IOException {
        Temporary(String message) { super(message); }
    }

    private final String jobs;
    private final HttpClient client = HttpClient.newHttpClient();
    private final String token;

    Paddle(String token) {
        this(token, "https://paddleocr.aistudio-app.com/api/v2/ocr/jobs");
    }

    Paddle(String token, String jobs) {
        this.jobs = jobs;
        if (token == null || token.isBlank()) throw new IllegalArgumentException("请配置 PADDLEOCR_ACCESS_TOKEN");
        this.token = token.strip();
    }

    String submit(Path file, boolean photo, Instant deadline) throws IOException, InterruptedException {
        String boundary = UUID.randomUUID().toString();
        String options = JSON.writeValueAsString(Map.of(
                "useDocOrientationClassify", photo, "useDocUnwarping", false, "useLayoutDeform", photo,
                "useLayoutDetection", true, "layoutShapeMode", "quad", "layoutUnclipRatio", 1.0,
                "returnMarkdownImages", false, "visualize", false));
        String header = "--" + boundary + "\r\nContent-Disposition: form-data; name=\"model\"\r\n\r\nPaddleOCR-VL-1.8\r\n"
                + "--" + boundary + "\r\nContent-Disposition: form-data; name=\"optionalPayload\"\r\n\r\n" + options + "\r\n"
                + "--" + boundary + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\"page.png\"\r\n"
                + "Content-Type: application/octet-stream\r\n\r\n";
        var body = HttpRequest.BodyPublishers.concat(HttpRequest.BodyPublishers.ofString(header),
                HttpRequest.BodyPublishers.ofFile(file), HttpRequest.BodyPublishers.ofString("\r\n--" + boundary + "--\r\n"));
        var request = HttpRequest.newBuilder(URI.create(jobs)).POST(body)
                .header("Content-Type", "multipart/form-data; boundary=" + boundary);
        String id = job(request, deadline).path("jobId").asText("");
        if (id.isEmpty()) throw new IOException("OCR 未返回任务编号");
        return id;
    }

    Result await(String id, int page, Instant deadline) throws IOException, InterruptedException {
        var uri = URI.create(jobs + "/" + URLEncoder.encode(id, StandardCharsets.UTF_8).replace("+", "%20"));
        while (true) {
            var data = job(HttpRequest.newBuilder(uri), deadline);
            switch (data.path("state").asText()) {
                case "done" -> {
                    String link = data.path("resultUrl").path("jsonUrl").asText();
                    if (!link.startsWith("https://")) throw new IOException("无效的 OCR 结果地址");
                    var doc = request(HttpRequest.newBuilder(URI.create(link)), deadline);
                    var pages = doc.path("result").path("layoutParsingResults");
                    if (pages.size() != 1) throw new IOException("OCR 返回的页数异常");
                    return normalize(pages.path(0).path("prunedResult"), page);
                }
                case "pending", "running" -> Thread.sleep(2000);
                case "failed" -> throw new IOException("飞桨解析任务失败");
                default -> throw new IOException("OCR 返回了未知的任务状态");
            }
        }
    }

    private JsonNode job(HttpRequest.Builder req, Instant deadline) throws IOException, InterruptedException {
        var data = request(req.header("Authorization", "Bearer " + token), deadline);
        int code = data.path("code").asInt();
        if (code != 0) throw new IOException("飞桨任务错误码 " + code);
        return data.path("data");
    }

    private JsonNode request(HttpRequest.Builder builder, Instant deadline) throws IOException, InterruptedException {
        long ms = Duration.between(Instant.now(), deadline).toMillis();
        if (ms <= 0) throw new Temporary("OCR 超时");
        var req = builder.timeout(Duration.ofMillis(Math.min(ms, 60000))).build();
        HttpResponse<byte[]> response;
        try {
            response = client.send(req, HttpResponse.BodyHandlers.ofByteArray());
        } catch (IOException ex) {
            throw new Temporary("OCR 网络请求失败");
        }
        int status = response.statusCode();
        if (status >= 500 || status == 408 || status == 429) throw new Temporary("OCR HTTP " + status);
        if (status / 100 != 2) throw new IOException("飞桨请求失败 HTTP " + status);
        return JSON.readTree(response.body());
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
