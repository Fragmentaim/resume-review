package cn.byfragments.resume.observability;

import com.sun.management.OperatingSystemMXBean;
import com.zaxxer.hikari.HikariDataSource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.lang.management.ManagementFactory;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;

@Slf4j
@RestController
class PerformanceController {
    private final HikariDataSource pool;
    private final JdbcTemplate jdbc;
    private final RestClient rabbit;

    PerformanceController(HikariDataSource pool, JdbcTemplate jdbc, @Value("${monitor.rabbit-url}") String url) {
        this.pool = pool;
        this.jdbc = jdbc;
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(1500);
        factory.setReadTimeout(2000);
        rabbit = RestClient.builder().baseUrl(url).requestFactory(factory).build();
    }

    record Snapshot(Instant at, double cpu, long heap, long limit, int threads, int peak, int daemon,
                    Database database, Map<String, Map<String, Long>> queues) {}
    record Database(int connections, int max, int blocked, int active, int idle, int waiting, int capacity) {}

    @GetMapping("/api/admin/performance")
    Snapshot snapshot() {
        var threads = ManagementFactory.getThreadMXBean();
        var heap = ManagementFactory.getMemoryMXBean().getHeapMemoryUsage();
        var os = ManagementFactory.getPlatformMXBean(OperatingSystemMXBean.class);
        return new Snapshot(Instant.now(), os.getProcessCpuLoad(), heap.getUsed(), heap.getMax(),
                threads.getThreadCount(), threads.getPeakThreadCount(), threads.getDaemonThreadCount(),
                database(), queues());
    }

    private Database database() {
        var stats = pool.getHikariPoolMXBean();
        int active = stats.getActiveConnections(), idle = stats.getIdleConnections();
        return jdbc.queryForObject("""
                SELECT numbackends, current_setting('max_connections')::int,
                       (SELECT count(*) FROM pg_stat_activity
                        WHERE datname = current_database() AND wait_event_type = 'Lock')
                FROM pg_stat_database WHERE datname = current_database()
                """, (rs, row) -> new Database(rs.getInt(1), rs.getInt(2), rs.getInt(3),
                active, idle, stats.getThreadsAwaitingConnection(), pool.getMaximumPoolSize()));
    }

    private Map<String, Map<String, Long>> queues() {
        try {
            String body = rabbit.get().uri("/metrics/detailed?family=queue_coarse_metrics&family=queue_consumer_count")
                    .retrieve().body(String.class);
            return body == null ? Map.of() : parseQueues(body);
        } catch (RestClientException e) {
            log.warn("RabbitMQ 监控读取失败 {}", e.getMessage());
            return Map.of();
        }
    }

    private static final Pattern SAMPLE = Pattern.compile(
            "(?m)^rabbitmq_detailed_queue_(messages_ready|messages_unacked|consumers)\\{[^}]*queue=\"(resume\\.[^\"]+)\"[^}]*} +([0-9]+)$");

    static Map<String, Map<String, Long>> parseQueues(String body) {
        var queues = new LinkedHashMap<String, Map<String, Long>>();
        var sample = SAMPLE.matcher(body);
        while (sample.find()) {
            queues.computeIfAbsent(sample.group(2), k -> new LinkedHashMap<>())
                    .put(sample.group(1), Long.parseLong(sample.group(3)));
        }
        return queues;
    }
}
