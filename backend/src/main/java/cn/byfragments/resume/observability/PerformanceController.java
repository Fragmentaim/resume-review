package cn.byfragments.resume.observability;

import cn.byfragments.resume.common.ApiError;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.Optional;

@RestController
record PerformanceController(Optional<CloudMetrics> cloud) {
    @GetMapping("/api/admin/performance")
    CloudMetrics.Dashboard performance() {
        return cloud.orElseThrow(() -> new ApiError(503, "not_configured", "尚未配置云监控指标库"))
                .recent(Instant.now().getEpochSecond());
    }
}
