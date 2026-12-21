package cn.byfragments.resume;

import static cn.byfragments.resume.Api.*;

import static java.nio.charset.StandardCharsets.UTF_8;

import com.fasterxml.jackson.databind.JsonNode;

import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.metrics.Meter;
import io.opentelemetry.api.trace.Span;

import jakarta.servlet.http.HttpServletResponse;

import java.io.*;
import java.net.URI;
import java.net.http.*;
import java.util.*;

final class ModelProxy {
    private final HttpClient http = HttpClient.newHttpClient();
    private final String base = env("TEAM_MODEL_URL","https://api.deepseek.com/anthropic").replaceFirst("/+$","");
    private final String key = env("MODEL_API_KEY","");

    void validate() {
        URI uri = URI.create(base);
        if (!"https".equals(uri.getScheme()) || uri.getHost()==null || key.isBlank())
            throw new IllegalArgumentException("需要配置团队模型服务 HTTPS 地址与凭据");
    }

    void forward(String path, byte[] body, HttpServletResponse response, Usage usage) throws Exception {
        var req = HttpRequest.newBuilder(URI.create(base+path))
            .header("Authorization","Bearer "+key).header("Anthropic-Version","2023-06-01")
            .header("Content-Type","application/json").POST(HttpRequest.BodyPublishers.ofByteArray(body)).build();
        var upstream = http.send(req,HttpResponse.BodyHandlers.ofInputStream());
        try (var in = upstream.body()) {
            String type = upstream.headers().firstValue("content-type").orElse("application/json");
            response.setStatus(upstream.statusCode());
            response.setContentType(type);
            var out = response.getOutputStream();
            if (usage == null || !type.startsWith("text/event-stream")) {
                in.transferTo(out);
                return;
            }
            var lines = new BufferedReader(new InputStreamReader(in,UTF_8));
            for (String line; (line=lines.readLine())!=null;) {
                out.write((line+"\n").getBytes(UTF_8));
                if (line.isEmpty()) out.flush();
                if (line.startsWith("data:") && line.substring(5).stripLeading().startsWith("{"))
                    usage.event(JSON.readTree(line.substring(5)));
            }
        }
    }

    static List<String> prompt(JsonNode request) {
        var messages = request.path("messages");
        var result = new ArrayList<String>();
        for (int i=messages.size()-1; i>=0; i--) {
            var msg = messages.get(i);
            if (!"user".equals(msg.path("role").asText())) continue;
            var content = msg.path("content");
            if (content.isTextual()) result.add(content.asText());
            for (var item:content) if ("text".equals(item.path("type").asText())) result.add(item.path("text").asText());
            break;
        }
        return result;
    }

    static final class Usage {
        final StringBuilder text = new StringBuilder();
        final Span span;
        final Meter meter;
        final String role;
        final long start;
        boolean first = true;
        int input, output, cached;

        Usage(Span span, Meter meter, String role, long start) {
            this.span=span;
            this.meter=meter;
            this.role=role;
            this.start=start;
        }
        void event(JsonNode event) {
            switch (event.path("type").asText()) {
                case "message_start" -> {
                    var usage = event.path("message").path("usage");
                    input=usage.path("input_tokens").asInt();
                    cached=usage.path("cache_read_input_tokens").asInt();
                }
                case "message_delta" -> output=event.path("usage").path("output_tokens").asInt();
                case "content_block_delta" -> {
                    if (first) {
                        first=false;
                        double seconds=(System.nanoTime()-start)/1e9;
                        span.setAttribute("llm.ttft",seconds);
                        meter.histogramBuilder("llm.ttft").setUnit("s").build().record(seconds,
                            Attributes.builder().put("agent",role).build());
                    }
                    text.append(event.path("delta").path("text").asText(""));
                }
            }
        }
        void finish() {
            span.setAttribute("llm.tokens.cached",cached);
            Map.of("input",input,"output",output).forEach((type,n)->{
                span.setAttribute("llm.tokens."+type,n.longValue());
                meter.counterBuilder("llm.tokens").build().add(n,
                    Attributes.builder().put("agent",role).put("type",type).build());
            });
        }
    }
}
