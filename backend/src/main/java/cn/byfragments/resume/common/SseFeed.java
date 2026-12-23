package cn.byfragments.resume.common;

import org.springframework.http.codec.ServerSentEvent;

import reactor.core.publisher.Flux;
import reactor.core.publisher.Signal;

import java.time.Duration;

public final class SseFeed {
    private SseFeed() {}

    public static <T> Flux<ServerSentEvent<T>> stream(Flux<T> updates) {
        var heartbeat = ServerSentEvent.<T>builder().comment("keep-alive").build();
        var ticks = Flux.interval(Duration.ofSeconds(15)).onBackpressureDrop()
                .map(tick -> Signal.next(heartbeat));
        // Pass completion through the merge so a finished OCR stream also cancels its timer.
        var data = updates.map(value -> ServerSentEvent.builder(value).build()).materialize();
        return Flux.merge(1, data, ticks).dematerialize();
    }
}
