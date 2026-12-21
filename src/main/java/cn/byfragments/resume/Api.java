package cn.byfragments.resume;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import io.javalin.Javalin;
import io.javalin.http.Context;
import io.javalin.http.HttpResponseException;
import org.slf4j.LoggerFactory;


import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

// The private draft manifest is shared with previously published versions.
record Page(@JsonProperty("No") int no, @JsonProperty("Width") int width, @JsonProperty("Height") int height) {}
record Asset(@JsonProperty("ID") String id, @JsonProperty("OriginalName") String originalName,
             @JsonProperty("Pages") List<Page> pages) {}
record Version(String id, String documentId, String storageKey, String originalName, String source, int versionNo) {}
record User(String id, String email, String role, boolean enabled, Instant createdAt) {}

final class ApiError extends RuntimeException {
    final int status;
    final String code;

    ApiError(int status, String code, String message) {
        super(message);
        this.status = status;
        this.code = code;
    }

    static ApiError conflict(String message) { return new ApiError(409, "conflict", message); }
    static ApiError notFound() { return new ApiError(404, "not_found", "找不到该记录"); }
}

final class Api {
    static final ObjectMapper JSON = new ObjectMapper().registerModule(new JavaTimeModule())
        .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
        .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);

    static String env(String key, String fallback) {
        String value = System.getenv(key);
        return value == null || value.isEmpty() ? fallback : value;
    }

    static String id(String raw) {
        try {
            return UUID.fromString(raw).toString();
        } catch (IllegalArgumentException e) {
            throw new ApiError(400, "invalid_id", "记录 ID 无效");
        }
    }

    static User user(Context ctx) { return ctx.attribute("user"); }

    static JsonNode body(Context ctx) {
        byte[] raw = ctx.bodyAsBytes();
        if (raw.length > 65536) throw new ApiError(400, "invalid_request", "请求内容格式错误");
        try {
            JsonNode value = JSON.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).readTree(raw);
            if (!value.isObject()) throw new ApiError(400, "invalid_request", "请求内容格式错误");
            return value;
        } catch (java.io.IOException e) {
            throw new ApiError(400, "invalid_request", "请求内容格式错误");
        }
    }

    private static void error(Context ctx, int status, String code, String message) {
        ctx.status(status).json(Map.of("error", Map.of("code", code, "message", message)));
    }

    static void configure(Javalin app) {
        app.before(ctx -> {
            ctx.header("X-Content-Type-Options", "nosniff").header("Referrer-Policy", "same-origin")
                .header("X-Frame-Options", "DENY");
            if (ctx.path().startsWith("/api/")) ctx.header("Cache-Control", "no-store");
            String site = ctx.header("Sec-Fetch-Site");
            if (!List.of("GET", "HEAD").contains(ctx.req().getMethod()) &&
                ("cross-site".equals(site) || "same-site".equals(site)))
                throw new ApiError(403, "origin", "无法从当前页面提交此请求");
        });
        app.exception(ApiError.class, (e, ctx) -> error(ctx, e.status, e.code, e.getMessage()));
        app.exception(Exception.class, (e, ctx) -> {
            LoggerFactory.getLogger(Api.class).error("请求失败 {}", ctx.path(), e);
            if (!ctx.res().isCommitted()) error(ctx, 500, "internal", "服务暂时无法完成请求");
        });
        app.exception(HttpResponseException.class, (e, ctx) -> {
            if (e.getStatus() == 404 && ctx.path().startsWith("/api/")) {
                if (ctx.req().getMethod().equals("GET")) error(ctx, 404, "not_found", "接口不存在");
                else ctx.status(405);
            } else ctx.status(e.getStatus()).result(e.getMessage());
        });
    }
}
