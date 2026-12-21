package cn.byfragments.resume.common;

import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.util.concurrent.CopyOnWriteArraySet;

public final class SseFeed {
    private final CopyOnWriteArraySet<SseEmitter> clients = new CopyOnWriteArraySet<>();

    public SseEmitter subscribe() {
        var emitter = new SseEmitter(0L);
        subscribe(emitter);
        return emitter;
    }

    public void subscribe(SseEmitter emitter) {
        clients.add(emitter);
        emitter.onCompletion(() -> clients.remove(emitter));
        emitter.onTimeout(emitter::complete);
        emitter.onError(error -> clients.remove(emitter));
    }

    public boolean isEmpty() { return clients.isEmpty(); }

    public void heartbeat() { broadcast(SseEmitter.event().comment("keep-alive")); }
    public void send(Object snapshot) { broadcast(SseEmitter.event().data(snapshot)); }

    private void broadcast(SseEmitter.SseEventBuilder event) {
        for (var client : clients) {
            try {
                client.send(event);
            } catch (IOException | IllegalStateException disconnected) {
                clients.remove(client);
            }
        }
    }

    public void complete() {
        clients.forEach(SseEmitter::complete);
        clients.clear();
    }

    public void completeWithError(Exception error) {
        clients.forEach(c -> c.completeWithError(error));
        clients.clear();
    }
}
