package cn.byfragments.resume.team;

import static cn.byfragments.resume.common.Api.JSON;

import static java.nio.charset.StandardCharsets.UTF_8;

import cn.byfragments.resume.common.ApiError;
import cn.byfragments.resume.observability.Telemetry;
import cn.byfragments.resume.observability.ModelProxy;

import com.fasterxml.jackson.core.JsonProcessingException;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import io.modelcontextprotocol.spec.McpSchema.JSONRPCRequest;
import lombok.extern.slf4j.Slf4j;

import org.eclipse.jetty.server.*;
import org.eclipse.jetty.server.handler.AbstractHandler;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.stereotype.Component;

import java.io.*;
import java.net.InetSocketAddress;
import java.net.UnixDomainSocketAddress;
import java.nio.channels.Channels;
import java.nio.channels.SocketChannel;
import java.nio.file.*;
import java.time.Duration;
import java.util.concurrent.*;

@Component
@Slf4j
final class TeamGateway extends AbstractHandler implements AutoCloseable {
    private final Server server;
    private final RestClient client;
    private final ConcurrentMap<String, TeamSession> sessions = new ConcurrentHashMap<>();
    private final Telemetry telemetry;
    private final ModelProxy model;
    private final TeamProtocol protocol;
    private final ScheduledExecutorService deadlines = Executors.newSingleThreadScheduledExecutor();

    TeamGateway(Telemetry telemetry, TeamProtocol protocol, ModelProxy model,
                @Value("${TEAM_HTTP_HOST:127.0.0.1}") String host,
                @Value("${TEAM_HTTP_PORT:0}") int port) throws Exception {
        this.protocol = protocol;
        this.model = model;
        this.telemetry = telemetry;
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(5));
        factory.setReadTimeout(Duration.ofSeconds(65));
        client = RestClient.builder().requestFactory(factory).build();

        server = new Server(new InetSocketAddress(host, port));
        ((ServerConnector) server.getConnectors()[0]).setIdleTimeout(Duration.ofMinutes(30).toMillis());
        server.setHandler(this);
        server.start();
    }

    int port() {
        return ((ServerConnector) server.getConnectors()[0]).getLocalPort();
    }

    AutoCloseable listen(TeamSession session) {
        var key = "Bearer " + session.token;
        sessions.put(key, session);
        return () -> sessions.remove(key, session);
    }

    @Override
    public void handle(
            String target, Request request, HttpServletRequest req, HttpServletResponse res) {
        request.setHandled(true);
        var auth = req.getHeader("Authorization");
        var session = auth == null ? null : sessions.get(auth);
        if (session == null) {
            res.setStatus(401);
            return;
        }
        try {
            if (!req.getMethod().equals("POST")) {
                res.setStatus(405);
                return;
            }
            if (target.equals("/v1/logs")) {
                model.logs(JSON.readTree(req.getInputStream()));
                res.setContentType("application/json");
                res.getWriter().write("{}");
                return;
            }
            if (target.equals("/changed")) {
                session.changed(TeamSession.Part.HISTORY);
                res.setStatus(204);
                return;
            }
            var parts = target.split("/", 4);
            if (parts.length < 3
                    || !TeamProtocol.ROLES.contains(parts[2])
                    || (parts.length == 4 && !parts[1].equals("model"))) {
                res.setStatus(404);
                return;
            }
            var role = parts[2];
            var in = req.getInputStream();
            switch (parts[1]) {
                case "runtime" -> {
                    telemetry.runtime(session.id(), role, JSON.readTree(in));
                    res.setStatus(204);
                }
                case "mcp" -> {
                    var body = in.readNBytes((2 << 20) + 1);
                    if (body.length > (2 << 20)) {
                        res.setStatus(400);
                        return;
                    }
                    var rpc = JSON.readTree(body);
                    if (rpc == null || !rpc.isObject()) res.setStatus(400);
                    else if (!rpc.has("id")) res.setStatus(202);
                    else {
                        res.setContentType("application/json");
                        var message = JSON.treeToValue(rpc, JSONRPCRequest.class);
                        JSON.writeValue(res.getOutputStream(), protocol.respond(session, role, message));
                    }
                }
                case "model" -> {
                    if (parts.length != 4
                            || !(parts[3].equals("v1/messages")
                                    || parts[3].equals("v1/messages/count_tokens"))) {
                        res.setStatus(404);
                        return;
                    }
                    model.forward("/" + parts[3], in.readAllBytes(), res);
                }
                default -> res.setStatus(404);
            }
        } catch (JsonProcessingException | ApiError e) {
            res.setStatus(400);
        } catch (Exception e) {
            log.error("团队网关请求失败 {}", session.id(), e);
            res.setStatus(502);
        }
    }

    void launch(Path dir, String command) throws IOException {
        var socket = dir.getParent().resolve("launch.sock");
        try (var channel = SocketChannel.open(UnixDomainSocketAddress.of(socket))) {
            var timeout = deadlines.schedule(() -> {
                channel.close();
                return null;
            }, 45, TimeUnit.SECONDS);
            try {
                Channels.newOutputStream(channel).write((command + "\n").getBytes(UTF_8));
                var response = new BufferedReader(Channels.newReader(channel, UTF_8)).readLine();
                if (!"ready".equals(response)) throw new IOException("团队沙箱操作失败");
            } finally {
                timeout.cancel(false);
            }
        }
    }

    void command(TeamSession team, String action, Object params) throws IOException {
        try {
            client.post().uri("http://resume-team-" + team.id() + ":9742/" + action)
                    .headers(headers -> headers.setBearerAuth(team.token))
                    .body(params).retrieve().toBodilessEntity();
        } catch (RestClientException e) {
            if (action.equals("stop") && (e.getCause() instanceof java.net.UnknownHostException
                    || e.getCause() instanceof java.net.ConnectException)) return;
            throw new IOException("团队指令失败 " + action, e);
        }
    }

    @Override
    public void close() throws Exception {
        deadlines.shutdownNow();
        server.stop();
    }
}
