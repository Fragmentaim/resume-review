package cn.byfragments.resume.observability;

import cn.byfragments.resume.SpringIT;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class RuntimeMetricsTest extends SpringIT {
    @Test
    void recordsRequestsAndPoolPressureWithoutExposingActuator(@Autowired MeterRegistry metrics) throws Exception {
        mvc.perform(get("/api/auth/csrf")).andExpect(status().isNoContent());
        assertNotNull(metrics.get("http.server.requests").tag("uri", "/api/auth/csrf").tag("status", "204").timer());
        assertNotNull(metrics.get("hikaricp.connections.pending").gauge());
        mvc.perform(get("/actuator/metrics")).andExpect(status().isNotFound());
    }
}
