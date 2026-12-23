package cn.byfragments.resume.common;

import org.junit.jupiter.api.Test;

import reactor.core.publisher.Flux;
import reactor.test.StepVerifier;

import java.time.Duration;

class SseFeedTest {
    @Test
    void heartbeatStopsAtCompletion() {
        StepVerifier.withVirtualTime(() -> SseFeed.stream(Flux.just("done").delayElements(Duration.ofSeconds(20))))
                .thenAwait(Duration.ofSeconds(15))
                .expectNextMatches(event -> "keep-alive".equals(event.comment()) && event.data() == null)
                .thenAwait(Duration.ofSeconds(5))
                .expectNextMatches(event -> "done".equals(event.data()))
                .verifyComplete();
    }

    @Test
    void propagatesFailure() {
        StepVerifier.create(SseFeed.stream(Flux.error(new IllegalStateException())))
                .expectError(IllegalStateException.class).verify();
    }
}
