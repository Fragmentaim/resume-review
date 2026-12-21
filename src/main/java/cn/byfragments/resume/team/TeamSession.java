package cn.byfragments.resume.team;

import static cn.byfragments.resume.common.Api.JSON;

import cn.byfragments.resume.common.ApiError;
import cn.byfragments.resume.common.SseFeed;
import cn.byfragments.resume.document.DocumentService;
import cn.byfragments.resume.document.Version;
import cn.byfragments.resume.observability.Telemetry;
import cn.byfragments.resume.render.Renderer;
import cn.byfragments.resume.revision.Drafts;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;

final class TeamSession {
    final Path dir;
    final TeamData data;
    final Drafts drafts;
    final TeamMcp mcp;
    private final TeamGateway gateway;
    private boolean deleted;
    private AutoCloseable listener;
    private final SseFeed events = new SseFeed();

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

    void heartbeat() { events.heartbeat(); }

    void changed() {
        synchronized (events) {
            if (events.isEmpty()) return;
            try {
                events.send(snapshot());
            } catch (Exception error) {
                events.completeWithError(error);
            }
        }
    }

    void send(JsonNode message) throws Exception {
        String role = message.path("role").asText("");
        String text = message.path("text").asText("");
        String reply = message.path("reply").asText("");
        String option = message.path("option").asText("");
        boolean valid = option.isEmpty() ? !text.isBlank() : !reply.isEmpty() && text.isEmpty();
        if (!TeamMcp.ROLES.contains(role) || !valid) throw ApiError.conflict("请选择成员并输入消息或选择答案");
        wake();
        gateway.command(dir, "send", Map.of("id", UUID.randomUUID(), "role", role,
                "text", text, "reply", reply, "option", option));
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
        deleted = true;
        events.complete();
        if (listener != null) listener.close();
        try {
            if (Files.exists(dir)) gateway.launch(dir, "purge " + id());
        } finally {
            drafts.release();
        }
    }

    ObjectNode snapshot() throws Exception {
        JsonNode history;
        try (var input = Files.newInputStream(dir.resolve("history.json"), LinkOption.NOFOLLOW_LINKS)) {
            history = JSON.readTree(input);
        } catch (NoSuchFileException e) {
            history = JSON.createObjectNode();
        }
        var state = JSON.createObjectNode();
        for (String field : List.of("messages", "activity", "working", "tasks")) {
            state.set(
                    field, history.hasNonNull(field) ? history.get(field) : JSON.createArrayNode());
        }
        state.set("locations", data.locations());
        state.set("jobs", data.jobs());
        state.set("annotations", data.annotations());
        drafts.snapshot(state);
        return state;
    }

    SseEmitter watch() throws Exception {
        synchronized (events) {
            var state = snapshot();
            var emitter = events.subscribe();
            emitter.send(state);
            return emitter;
        }
    }
}
