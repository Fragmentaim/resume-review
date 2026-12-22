package cn.byfragments.resume.parsing;

import cn.byfragments.resume.account.User;
import cn.byfragments.resume.common.SseFeed;
import cn.byfragments.resume.document.DocumentService;

import org.springframework.context.event.EventListener;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.concurrent.ConcurrentHashMap;

@RestController
@RequestMapping("/api/versions/{id}/ocr")
final class OcrController {
    private final DocumentService documents;
    private final PageQueue queue;
    private final OcrMapper pages;
    private final ConcurrentHashMap<String, SseFeed> streams = new ConcurrentHashMap<>();

    OcrController(DocumentService documents, PageQueue queue, OcrMapper pages) {
        this.documents = documents;
        this.queue = queue;
        this.pages = pages;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void retry(@AuthenticationPrincipal User user, @PathVariable String id) throws Exception {
        queue.retryFailed(documents.version(user.id(), id).id());
    }

    @GetMapping(produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    SseEmitter watch(@AuthenticationPrincipal User user, @PathVariable String id) {
        String version = documents.version(user.id(), id).id();
        var emitter = new SseEmitter(0L);
        streams.compute(version, (key, existing) -> {
            var feed = existing == null ? new SseFeed() : existing;
            feed.subscribe(emitter);
            return refresh(key, feed);
        });
        return emitter;
    }

    @EventListener
    void changed(PageQueue.Changed event) {
        streams.computeIfPresent(event.versionId(), this::refresh);
    }

    private SseFeed refresh(String id, SseFeed feed) {
        try {
            var states = pages.states(id);
            feed.send(states);
            if (states.stream().anyMatch(OcrMapper.State::pending)) return feed;
            feed.complete();
        } catch (RuntimeException ex) {
            feed.completeWithError(ex);
        }
        return null;
    }

    @Scheduled(fixedDelay = 15000)
    void heartbeat() {
        streams.keySet().forEach(id -> streams.computeIfPresent(id, (key, feed) -> {
            feed.heartbeat();
            return feed.isEmpty() ? null : feed;
        }));
    }
}
