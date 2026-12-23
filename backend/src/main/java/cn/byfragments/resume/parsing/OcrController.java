package cn.byfragments.resume.parsing;

import cn.byfragments.resume.account.User;
import cn.byfragments.resume.common.SseFeed;
import cn.byfragments.resume.document.service.DocumentService;

import lombok.RequiredArgsConstructor;

import org.springframework.context.event.EventListener;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import reactor.core.publisher.Flux;
import reactor.core.publisher.Sinks;
import reactor.core.scheduler.Schedulers;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/versions/{id}/ocr")
@RequiredArgsConstructor
final class OcrController {
    private final DocumentService documents;
    private final PageQueue queue;
    private final OcrMapper pages;
    private final Sinks.Many<String> changes = Sinks.many().multicast().directBestEffort();

    @PostMapping
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void retry(@AuthenticationPrincipal User user, @PathVariable UUID id) {
        queue.retryFailed(documents.version(user.id(), id).id().toString());
    }

    @GetMapping(produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    Flux<ServerSentEvent<List<OcrMapper.State>>> watch(@AuthenticationPrincipal User user, @PathVariable UUID id) {
        String version = documents.version(user.id(), id).id().toString();
        var states = changes.asFlux().filter(version::equals)
                .mergeWith(Flux.just(version))
                .onBackpressureLatest()
                .publishOn(Schedulers.boundedElastic(), 1)
                .map(pages::states)
                .takeUntil(rows -> rows.stream().noneMatch(OcrMapper.State::pending));
        return SseFeed.stream(states);
    }

    @EventListener
    synchronized void changed(PageQueue.Changed event) {
        changes.emitNext(event.versionId(), Sinks.EmitFailureHandler.FAIL_FAST);
    }
}
