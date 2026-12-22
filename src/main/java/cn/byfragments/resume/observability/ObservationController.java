package cn.byfragments.resume.observability;

import cn.byfragments.resume.common.Api;
import cn.byfragments.resume.common.ApiError;

import io.opentelemetry.api.trace.SpanId;

import org.slf4j.LoggerFactory;
import org.springframework.web.bind.annotation.*;

import java.util.Optional;

@RestController
@RequestMapping("/api/admin/observations")
record ObservationController(Optional<SlsArchive> archive) {
    @GetMapping({"", "/{runId}/{callId}"})
    Object query(@PathVariable(required = false) String runId,
                 @PathVariable(required = false) String callId) {
        var logs = archive.orElseThrow(() -> new ApiError(503, "not_configured", "尚未配置 SLS 观测数据源"));
        if (runId != null) {
            runId = Api.id(runId);
            if (!SpanId.isValid(callId)) throw new ApiError(400, "invalid_span", "调用 ID 无效");
        }
        try {
            return runId == null ? logs.recent() : logs.body(runId,callId);
        } catch (Exception e) {
            LoggerFactory.getLogger(ObservationController.class).error("SLS 查询失败 {} {}",runId,e.getClass().getSimpleName());
            throw new ApiError(502,"archive_unavailable","日志尚未就绪或查询失败，请稍后重试");
        }
    }
}
