package cn.byfragments.resume.team;

import static cn.byfragments.resume.common.Api.JSON;

import cn.byfragments.resume.common.ApiError;
import cn.byfragments.resume.common.SseFeed;
import cn.byfragments.resume.document.entity.Version;
import cn.byfragments.resume.document.service.DocumentService;
import cn.byfragments.resume.observability.Telemetry;
import cn.byfragments.resume.render.Renderer;
import cn.byfragments.resume.revision.Drafts;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import org.springframework.http.codec.ServerSentEvent;

import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;
import reactor.core.scheduler.Schedulers;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;

final class TeamSession {
    final Path dir;
    final TeamData data;
    final Drafts drafts;
    final TeamMcp mcp;
    private final TeamGateway gateway;
    private boolean deleted;
    private AutoCloseable listener;
    enum Part { HISTORY, ANNOTATIONS, JOBS, LOCATIONS, DRAFT }
    private record Change(long number, Part part) {}
    private final Sinks.Many<Change> changes = Sinks.many().replay().latestOrDefault(new Change(0, Part.HISTORY));
    private long sequence;

    TeamSession(
            Version version,
            Path dir,
            TeamData data,
            DocumentService store,
            TeamGateway gateway,
            Renderer renderer,
            Telemetry telemetry) {
        this.dir = dir;
        this.data = data;
        this.gateway = gateway;
        drafts = new Drafts(version, renderer, store, dir);
        mcp = new TeamMcp(data, drafts, renderer.path(version.storageKey()), telemetry, this::changed);
    }

    String id() {
        return data.version();
    }

    void changed(Part part) {
        synchronized (changes) {
            if (!deleted) changes.emitNext(new Change(++sequence, part), Sinks.EmitFailureHandler.FAIL_FAST);
        }
    }

    record Message(String role, String text, String reply, String option) {}

    void send(Message message) throws Exception {
        String role = Objects.toString(message.role(), "");
        String text = Objects.toString(message.text(), "");
        String reply = Objects.toString(message.reply(), "");
        String option = Objects.toString(message.option(), "");
        boolean valid = option.isEmpty() ? !text.isBlank() : !reply.isBlank() && text.isEmpty();
        if (!valid || !TeamMcp.ROLES.contains(role))
            throw ApiError.conflict("请选择成员并输入消息或选择答案");
        wake();
        gateway.command(dir, "send", Map.of("id", UUID.randomUUID(), "role", role,
                "text", text, "reply", reply, "option", option));
    }

    void ignore(UUID id, boolean ignored) {
        data.ignore(id, ignored);
        changed(Part.ANNOTATIONS);
    }

    void decide(String revision, boolean accept) throws IOException {
        drafts.decide(revision, accept);
        changed(Part.DRAFT);
    }

    private synchronized void wake() throws Exception {
        if (deleted) throw ApiError.conflict("该版本已删除");
        if (listener == null) {
            drafts.prepare();
            listener = gateway.listen(this);
        }
        gateway.launch(dir, id());
    }

    synchronized void stop() throws IOException {
        if (listener != null && Files.exists(dir.resolve("control.sock")))
            gateway.command(dir, "stop", Map.of());
    }

    synchronized void release() throws Exception {
        synchronized (changes) {
            deleted = true;
            changes.emitComplete(Sinks.EmitFailureHandler.FAIL_FAST);
        }
        if (listener != null) listener.close();
        try {
            if (Files.exists(dir)) gateway.launch(dir, "purge " + id());
        } finally {
            drafts.release();
        }
    }

    private void history(ObjectNode state) throws IOException {
        JsonNode history;
        try (var input = Files.newInputStream(dir.resolve("history.json"), LinkOption.NOFOLLOW_LINKS)) {
            history = JSON.readTree(input);
        } catch (NoSuchFileException e) {
            history = JSON.createObjectNode();
        }
        for (String field : List.of("messages", "activity", "working", "tasks")) {
            state.set(
                    field, history.hasNonNull(field) ? history.get(field) : JSON.createArrayNode());
        }
    }

    private void read(Part part, ObjectNode state) throws IOException {
        switch (part) {
            case HISTORY -> history(state);
            case LOCATIONS -> state.set("locations", data.locations());
            case JOBS -> state.set("jobs", data.jobs());
            case ANNOTATIONS -> state.set("annotations", data.annotations());
            case DRAFT -> drafts.snapshot(state);
        }
    }

    ObjectNode snapshot() throws IOException {
        var state = JSON.createObjectNode();
        for (var part : Part.values()) read(part, state);
        return state;
    }

    Flux<ServerSentEvent<ObjectNode>> watch() {
        return Flux.defer(() -> {
            var last = new AtomicReference<Change>();
            var updates = changes.asFlux().onBackpressureLatest()
                    .concatMap(change -> Mono.fromCallable(() -> {
                        // A reconnect or skipped update needs a fresh baseline for all sections.
                        var previous = last.getAndSet(change);
                        if (previous == null || previous.number() + 1 != change.number()) return snapshot();
                        var patch = JSON.createObjectNode();
                        read(change.part(), patch);
                        return patch;
                    }).subscribeOn(Schedulers.boundedElastic()), 0);
            return SseFeed.stream(updates);
        });
    }
}
