package cn.byfragments.resume.observability;

import cn.byfragments.resume.common.Api;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

class PerformanceTest {
    @Test void sumsThreadStatesAtSameSampleTimeAndSeparatesQueues() throws Exception {
        var data = CloudMetrics.aggregate(Api.JSON.readTree("""
                [
                  {"metric":{"__name__":"jvm_thread_count","state":"waiting"},"values":[[101,"9"],[131,"10"]]},
                  {"metric":{"__name__":"jvm_thread_count","state":"runnable"},"values":[[101,"3"],[131,"4"]]},
                  {"metric":{"__name__":"ready","queue":"resume.pages"},"values":[[101,"0"],[131,"NaN"]]},
                  {"metric":{"__name__":"ready","queue":"resume.dead"},"values":[[101,"1"]]}
                ]
                """), 135);
        assertEquals(Map.of(101L, 12.0, 131L, 14.0), data.series().get("jvm_thread_count"));
        assertEquals(Map.of(101L, 0.0), data.series().get("ready:resume.pages"));
        assertEquals(Map.of(101L, 1.0), data.series().get("ready:resume.dead"));
    }
}
