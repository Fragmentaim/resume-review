package cn.byfragments.resume.observability;

import cn.byfragments.resume.common.ApiError;
import com.fasterxml.jackson.databind.JsonNode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.env.Environment;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.util.*;

@Component
@ConditionalOnProperty("SLS_METRICSTORE")
@Slf4j
final class CloudMetrics {
    private final RestClient client;

    CloudMetrics(Environment env) {
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(3000);
        factory.setReadTimeout(8000);
        String project = env.getRequiredProperty("SLS_TRACE_PROJECT");
        String host = java.net.URI.create(env.getRequiredProperty("SLS_ENDPOINT")).getHost();
        client = RestClient.builder().requestFactory(factory)
                .baseUrl("https://" + project + "." + host + "/prometheus/" + project + "/" + env.getRequiredProperty("SLS_METRICSTORE"))
                .defaultHeaders(headers -> headers.setBasicAuth(env.getRequiredProperty("SLS_ACCESS_KEY_ID"),
                        env.getRequiredProperty("SLS_ACCESS_KEY_SECRET"))).build();
    }

    private static final String SELECTOR = """
            {__name__=~"system_(cpu_time|memory_limit|linux_memory_available|paging_usage|filesystem_usage)|jvm_thread_count|jvm_cpu_recent_utilization|jvm_memory_(used|limit)|hikaricp_connections_(active|idle|max|pending)|postgresql_(backends|connection_max|database_locks)|rabbitmq_detailed_queue_(messages_ready|messages_unacked|consumers)",jvm_memory_type=~"heap|"}[15m]""";

    record Dashboard(long end, Map<String, SortedMap<Long, Double>> series) {}

    Dashboard recent(long end) {
        try {
            var response = client.get().uri("/api/v1/query?query={expr}&time={end}", SELECTOR, end)
                    .retrieve().body(JsonNode.class);
            if (response != null && "success".equals(response.path("status").asText()))
                return aggregate(response.at("/data/result"), end);
        } catch (RestClientException e) {
            log.warn("云监控查询失败 {}", e.getClass().getSimpleName());
        }
        throw new ApiError(502, "metrics_unavailable", "无法读取云监控指标");
    }

    static Dashboard aggregate(JsonNode rows, long end) {
        var series = new LinkedHashMap<String, SortedMap<Long, Double>>();
        for (var row : rows) {
            var labels = row.path("metric");
            String name = labels.path("__name__").asText();
            if (name.equals("system_cpu_time"))
                name = "idle".equals(labels.path("state").asText()) ? "cpu_idle" : "cpu_busy";
            if (name.equals("system_paging_usage") || name.equals("system_filesystem_usage"))
                name += ":" + labels.path("state").asText();
            if (labels.has("queue")) name += ":" + labels.get("queue").asText();
            var values = series.computeIfAbsent(name, key -> new TreeMap<>());
            for (var point : row.path("values")) {
                double value = point.get(1).asDouble(Double.NaN);
                if (Double.isFinite(value) && value >= 0)
                    values.merge(point.get(0).asLong(), value, Double::sum);
            }
        }
        var idle = series.remove("cpu_idle");
        var busy = series.remove("cpu_busy");
        if (idle != null && busy != null) {
            var usage = new TreeMap<Long, Double>();
            Long previous = null;
            for (long t : busy.keySet()) {
                if (!idle.containsKey(t)) continue;
                if (previous != null && t - previous <= 65) {
                    double work = busy.get(t) - busy.get(previous);
                    double rest = idle.get(t) - idle.get(previous);
                    if (work >= 0 && rest >= 0 && work + rest > 0)
                        usage.put(t, work / (work + rest));
                }
                previous = t;
            }
            series.put("system_cpu_usage", usage);
        }
        return new Dashboard(end, series);
    }
}
