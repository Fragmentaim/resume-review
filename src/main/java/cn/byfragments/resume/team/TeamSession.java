package cn.byfragments.resume.team;

import static cn.byfragments.resume.common.Api.JSON;
import static org.springframework.util.StringUtils.hasLength;
import static org.springframework.util.StringUtils.hasText;

import cn.byfragments.resume.common.ApiError;
import cn.byfragments.resume.common.SseFeed;
import cn.byfragments.resume.revision.Drafts;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import lombok.RequiredArgsConstructor;
import org.springframework.http.codec.ServerSentEvent;

import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;
import reactor.core.scheduler.Schedulers;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;

@RequiredArgsConstructor
final class TeamSession implements AutoCloseable {
    final String token = UUID.randomUUID().toString();
    final Path dir;
    final TeamData data;
    final Drafts drafts;
    final Path original;
    private final SandboxClient sandbox;
    private boolean closed;
    private AutoCloseable registration;
    enum Part { HISTORY, ANNOTATIONS, JOBS, LOCATIONS, DRAFT }
    private record Change(long number, Part part) {}
    private final Sinks.Many<Change> changes = Sinks.many().replay().latestOrDefault(new Change(0, Part.HISTORY));
    private long sequence;

    String id() {
        return data.version();
    }

    void changed(Part part) {
        synchronized (changes) {
            if (!closed) changes.emitNext(new Change(++sequence, part), Sinks.EmitFailureHandler.FAIL_FAST);
        }
    }

    record Message(String role, String text, String reply, String option) {
        void validate() {
            boolean valid = hasLength(option) ? hasText(reply) && !hasLength(text) : hasText(text);
            if (!valid || role == null || !TeamProtocol.ROLES.contains(role))
                throw ApiError.conflict("请选择成员并输入消息或选择答案");
        }
    }

    void send(Message message) throws Exception {
        message.validate();
        wake();
        ObjectNode command = JSON.valueToTree(message);
        sandbox.command(this, "send", command.put("id", UUID.randomUUID().toString()));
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
        if (closed) throw ApiError.conflict("该版本已删除");
        if (registration == null) {
            drafts.prepare();
            registration = sandbox.register(this);
        }
        sandbox.launch(dir, "start " + id() + " " + token);
    }

    synchronized void stop() throws IOException {
        if (registration != null)
            sandbox.command(this, "stop", Map.of());
    }

    @Override
    public synchronized void close() throws Exception {
        synchronized (changes) {
            closed = true;
            changes.emitComplete(Sinks.EmitFailureHandler.FAIL_FAST);
        }
        if (registration != null) registration.close();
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

    private ObjectNode update(Change previous, Change change) throws IOException {
        if (previous == null || previous.number() + 1 != change.number()) return snapshot();
        var patch = JSON.createObjectNode();
        read(change.part(), patch);
        return patch;
    }

    Flux<ServerSentEvent<ObjectNode>> watch() {
        return Flux.defer(() -> {
            var last = new AtomicReference<Change>();
            var updates = changes.asFlux().onBackpressureLatest()
                    .concatMap(change -> Mono.fromCallable(() -> update(last.getAndSet(change), change))
                            .subscribeOn(Schedulers.boundedElastic()), 0);
            return SseFeed.stream(updates);
        });
    }
}
