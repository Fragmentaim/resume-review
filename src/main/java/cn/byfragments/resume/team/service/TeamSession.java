package cn.byfragments.resume.team.service;

import static cn.byfragments.resume.common.Api.JSON;
import static org.springframework.util.StringUtils.hasLength;
import static org.springframework.util.StringUtils.hasText;

import cn.byfragments.resume.common.ApiError;
import cn.byfragments.resume.common.SseFeed;
import cn.byfragments.resume.revision.Drafts;
import cn.byfragments.resume.team.data.TeamData;
import cn.byfragments.resume.team.mcp.TeamProtocol;
import cn.byfragments.resume.team.sandbox.SandboxClient;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.experimental.Accessors;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.web.context.request.RequestAttributes;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;
import reactor.core.scheduler.Schedulers;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;

@RequiredArgsConstructor
@Accessors(fluent = true)
public final class TeamSession implements AutoCloseable {
    @Getter final String token = UUID.randomUUID().toString();
    final Path dir;
    @Getter final TeamData data;
    @Getter final Drafts drafts;
    @Getter final Path original;
    private final SandboxClient sandbox;
    private boolean closed;
    private Runnable registration;
    public enum Part { HISTORY, ANNOTATIONS, JOBS, LOCATIONS, DRAFT }
    private record Change(long number, Part part) {}
    private final Sinks.Many<Change> changes = Sinks.many().replay().latestOrDefault(new Change(0, Part.HISTORY));
    private long sequence;
    private int requests;
    private long lastRequest;

    public TeamSession hold(RequestAttributes request) {
        synchronized (changes) {
            if (closed) throw ApiError.conflict("团队会话已关闭");
            requests++;
        }
        request.registerDestructionCallback("team", () -> {
            synchronized (changes) {
                requests--;
                lastRequest = System.nanoTime();
            }
        }, RequestAttributes.SCOPE_REQUEST);
        return this;
    }

    synchronized boolean retire(long before) {
        synchronized (changes) {
            if (requests > 0 || lastRequest >= before || changes.currentSubscriberCount() > 0) return false;
            close();
            return true;
        }
    }

    public String id() {
        return data.version();
    }

    public void changed(Part part) {
        synchronized (changes) {
            if (!closed) changes.emitNext(new Change(++sequence, part), Sinks.EmitFailureHandler.FAIL_FAST);
        }
    }

    public record Message(String role, String text, String reply, String option) {
        void validate() {
            boolean valid = hasLength(option) ? hasText(reply) && !hasLength(text) : hasText(text);
            if (!valid || role == null || !TeamProtocol.ROLES.contains(role))
                throw ApiError.conflict("请选择成员并输入消息或选择答案");
        }
    }

    public void send(Message message) throws IOException {
        message.validate();
        wake();
        ObjectNode command = JSON.valueToTree(message);
        sandbox.command(this, "send", command.put("id", UUID.randomUUID().toString()));
    }

    public void ignore(UUID id, boolean ignored) {
        data.ignore(id, ignored);
        changed(Part.ANNOTATIONS);
    }

    public void decide(String revision, boolean accept) throws IOException {
        drafts.decide(revision, accept);
        changed(Part.DRAFT);
    }

    private synchronized void wake() throws IOException {
        if (closed) throw ApiError.conflict("该版本已删除");
        if (registration == null) {
            drafts.prepare();
            registration = sandbox.register(this);
        }
        sandbox.launch(dir.getParent(), "start " + id() + " " + token);
    }

    public synchronized void stop() throws IOException {
        if (registration != null)
            sandbox.command(this, "stop", Map.of());
    }

    @Override
    public synchronized void close() {
        synchronized (changes) {
            closed = true;
            changes.emitComplete(Sinks.EmitFailureHandler.FAIL_FAST);
        }
        if (registration != null) registration.run();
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

    public Flux<ServerSentEvent<ObjectNode>> watch() {
        return Flux.defer(() -> {
            var last = new AtomicReference<Change>();
            var updates = changes.asFlux().onBackpressureLatest()
                    .concatMap(change -> Mono.fromCallable(() -> update(last.getAndSet(change), change))
                            .subscribeOn(Schedulers.boundedElastic()), 0);
            return SseFeed.stream(updates);
        });
    }
}
