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

    @Test void measuresCpuAcrossCoresAndSeparatesDiskAndSwapStates() throws Exception {
        var data = CloudMetrics.aggregate(Api.JSON.readTree("""
                [
                  {"metric":{"__name__":"system_cpu_time","state":"idle","cpu":"cpu0"},"values":[[10,"50"],[40,"75"],[70,"1"]]},
                  {"metric":{"__name__":"system_cpu_time","state":"idle","cpu":"cpu1"},"values":[[10,"10"],[40,"30"]]},
                  {"metric":{"__name__":"system_cpu_time","state":"user","cpu":"cpu0"},"values":[[10,"5"],[40,"10"],[70,"2"]]},
                  {"metric":{"__name__":"system_cpu_time","state":"user","cpu":"cpu1"},"values":[[10,"7"],[40,"17"]]},
                  {"metric":{"__name__":"system_filesystem_usage","state":"used"},"values":[[40,"80"]]},
                  {"metric":{"__name__":"system_filesystem_usage","state":"free"},"values":[[40,"15"]]},
                  {"metric":{"__name__":"system_paging_usage","state":"free"},"values":[[40,"12"]]}
                ]
                """), 70);
        assertEquals(Map.of(40L, .25), data.series().get("system_cpu_usage"));
        assertEquals(Map.of(40L, 80.0), data.series().get("system_filesystem_usage:used"));
        assertEquals(Map.of(40L, 15.0), data.series().get("system_filesystem_usage:free"));
        assertEquals(Map.of(40L, 12.0), data.series().get("system_paging_usage:free"));
    }
}
