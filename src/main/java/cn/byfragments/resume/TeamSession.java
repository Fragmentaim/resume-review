package cn.byfragments.resume;

import static cn.byfragments.resume.Api.JSON;

import static java.nio.charset.StandardCharsets.UTF_8;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import io.javalin.http.Context;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;

final class TeamSession {
    final Path dir;
    final TeamData data;
    final Drafts drafts;
    final TeamMcp mcp;
    private final TeamGateway gateway;
    private volatile boolean deleted;
    private AutoCloseable listener;
    private final AtomicReference<CompletableFuture<Void>> signal =
            new AtomicReference<>(new CompletableFuture<>());

    TeamSession(
            Version version,
            Path dir,
            TeamData data,
            TeamGateway gateway,
            Renderer renderer,
            Telemetry telemetry) {
        this.dir = dir;
        this.data = data;
        this.gateway = gateway;
        drafts = new Drafts(version, renderer, data, dir);
        mcp =
                new TeamMcp(
                        data,
                        drafts,
                        renderer.path(version.storageKey()),
                        telemetry,
                        this::changed);
    }

    String id() {
        return data.version().toString();
    }

    void changed() {
        signal.getAndSet(new CompletableFuture<>()).complete(null);
    }

    void send(JsonNode message) throws Exception {
        String role = message.path("role").asText("");
        String text = message.path("text").asText("");
        String reply = message.path("reply").asText("");
        String option = message.path("option").asText("");
        boolean valid = option.isEmpty() ? !text.isBlank() : !reply.isEmpty() && text.isEmpty();
        if (!TeamMcp.ROLES.contains(role) || !valid) throw ApiError.conflict("请选择成员并输入消息或选择答案");
        wake();
        gateway.command(
                dir,
                "send",
                Map.of(
                        "id",
                        UUID.randomUUID(),
                        "role",
                        role,
                        "text",
                        text,
                        "reply",
                        reply,
                        "option",
                        option));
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
        changed();
        if (listener != null) listener.close();
        try {
            if (Files.exists(dir)) gateway.launch(dir, "purge " + id());
        } finally {
            drafts.release();
        }
    }

    ObjectNode snapshot() throws Exception {
        JsonNode history;
        try {
            history = JSON.readTree(Drafts.readText(dir.resolve("history.json")));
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

    void watch(Context ctx) throws Exception {
        ctx.contentType("text/event-stream")
                .header("Cache-Control", "no-cache, no-transform")
                .header("X-Accel-Buffering", "no");
        var out = ctx.res().getOutputStream();
        while (true) {
            var wait = signal.get();
            if (deleted) return;
            out.write(("data: " + snapshot() + "\n\n").getBytes(UTF_8));
            out.flush();
            while (!wait.isDone()) {
                try {
                    wait.get(15, TimeUnit.SECONDS);
                } catch (TimeoutException e) {
                    out.write(": keep-alive\n\n".getBytes(UTF_8));
                    out.flush();
                }
            }
        }
    }
}
