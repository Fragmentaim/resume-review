package cn.byfragments.resume.observability;

import cn.byfragments.resume.common.ApiError;
import com.fasterxml.jackson.databind.JsonNode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.time.Instant;
import java.util.Map;

@Slf4j
@RestController
class ProfileController {
    private final RestClient client;

    ProfileController(@Value("${profiling.url}") String url) {
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(2000);
        factory.setReadTimeout(15000);
        client = RestClient.builder().baseUrl(url).requestFactory(factory).build();
    }

    @GetMapping("/api/admin/profiles/{type}")
    JsonNode profile(@PathVariable String type, @RequestParam(defaultValue = "15") int minutes) {
        String id = switch (type) {
            case "cpu" -> "process_cpu:cpu:nanoseconds:cpu:nanoseconds";
            case "memory" -> "memory:alloc_in_new_tlab_bytes:bytes:space:bytes";
            case "outside" -> "memory:alloc_outside_tlab_bytes:bytes:space:bytes";
            default -> throw ApiError.notFound();
        };
        if (minutes < 1 || minutes > 7 * 24 * 60)
            throw new ApiError(400, "invalid_range", "仅支持查询最近 7 天");
        long end = Instant.now().toEpochMilli();
        try {
            return client.post().uri("/querier.v1.QuerierService/SelectMergeStacktraces")
                    .body(Map.of("profileTypeID", id, "labelSelector", "{service_name=\"resume-review\"}",
                            "start", end - minutes * 60000L, "end", end, "maxNodes", 1500))
                    .retrieve().body(JsonNode.class);
        } catch (RestClientException e) {
            log.warn("性能剖析查询失败 {}", e.getMessage());
            throw new ApiError(502, "profile_unavailable", "无法读取性能剖析数据");
        }
    }
}
