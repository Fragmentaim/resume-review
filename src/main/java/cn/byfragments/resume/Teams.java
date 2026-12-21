package cn.byfragments.resume;

import io.javalin.Javalin;
import io.javalin.http.Context;

import org.slf4j.LoggerFactory;

import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

import javax.sql.DataSource;

final class Teams implements AutoCloseable {
    private final DataSource db;
    private final Renderer renderer;
    private final PageQueue queue;
    private final Telemetry telemetry;
    private final TeamGateway gateway;
    private final Map<String, TeamSession> sessions = new ConcurrentHashMap<>();
    private final Path root = Path.of(Api.env("TEAM_BRIDGE_DIR", "/bridge"));

    Teams(DataSource db, Renderer renderer, PageQueue queue, Telemetry telemetry) throws Exception {
        this.db = db;
        this.renderer = renderer;
        this.queue = queue;
        this.telemetry = telemetry;
        this.gateway = new TeamGateway(telemetry);
    }

    void routes(Javalin app) {
        String base = "/api/versions/{id}/team/";
        app.get(base + "events", ctx -> owned(ctx).watch(ctx));
        app.get(
                base + "preview",
                ctx -> {
                    var session = owned(ctx);
                    int page;
                    try {
                        page = Integer.parseInt(ctx.queryParam("page"));
                    } catch (NumberFormatException e) {
                        throw new ApiError(400, "page", "请输入页码");
                    }
                    ctx.contentType("image/png")
                            .result(session.drafts.preview(ctx.queryParam("revision"), page));
                });
        app.post(base + "{action}", this::action);
    }

    private TeamSession session(Version version) {
        return sessions.computeIfAbsent(
                version.id(),
                id ->
                        new TeamSession(
                                version,
                                root.resolve(id),
                                new TeamData(db, UUID.fromString(id)),
                                gateway,
                                renderer,
                                telemetry));
    }

    private TeamSession owned(Context ctx) throws Exception {
        return session(ResumeStore.version(db, Api.user(ctx).id(), ctx.pathParam("id")));
    }

    private void action(Context ctx) throws Exception {
        var team = owned(ctx);
        var input = Api.body(ctx);
        String revision = input.path("revision").asText("");
        String action = ctx.pathParam("action");
        switch (action) {
            case "send" -> team.send(input);
            case "stop" -> team.stop();
            case "ignore" -> {
                team.data.ignore(
                        Api.id(input.path("id").asText()), input.path("ignored").asBoolean());
                team.changed();
            }
            case "accept", "reject" -> {
                team.drafts.decide(revision, action.equals("accept"));
                team.changed();
            }
            case "commit" -> {
                var created = team.drafts.commit(revision);
                team.changed();
                try {
                    queue.queuePages(created.get("id").asText(), created.get("pages").size());
                } catch (Exception e) {
                    LoggerFactory.getLogger(Teams.class).error("解析投递失败 {}", created.get("id"), e);
                    throw new ApiError(503, "ocr_queue", "版本已保存，解析投递失败，请刷新后重试解析。");
                }
                ctx.status(201).json(created);
                return;
            }
            default -> throw ApiError.notFound();
        }
        ctx.status(204);
    }

    void release(Version version) throws Exception {
        var team = session(version);
        sessions.remove(version.id());
        team.release();
    }

    @Override
    public void close() throws Exception {
        gateway.close();
    }
}
