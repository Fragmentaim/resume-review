package cn.byfragments.resume.observability;

import org.junit.jupiter.api.Test;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.assertEquals;

class PerformanceTest {
    @Test void separatesQueueCountersAndIgnoresUnrelatedSamples() {
        var queues = PerformanceController.parseQueues("""
                rabbitmq_detailed_queue_messages_ready{vhost="/",queue="resume.pages"} 12
                rabbitmq_detailed_queue_messages_unacked{vhost="/",queue="resume.pages"} 2
                rabbitmq_detailed_queue_consumers{vhost="/",queue="resume.pages"} 1
                rabbitmq_detailed_queue_messages_ready{vhost="/",queue="resume.dead"} 0
                rabbitmq_detailed_queue_messages_ready{vhost="/",queue="other"} 7
                rabbitmq_detailed_queue_messages{vhost="/",queue="resume.pages"} 14
                """);
        assertEquals(Map.of("resume.pages", Map.of("messages_ready",12L,"messages_unacked",2L,"consumers",1L),
                            "resume.dead", Map.of("messages_ready",0L)), queues);
    }
}
