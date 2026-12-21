package cn.byfragments.resume;

import static cn.byfragments.resume.Api.JSON;

import static java.nio.charset.StandardCharsets.*;

import com.fasterxml.jackson.core.JsonProcessingException;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.eclipse.jetty.server.*;
import org.eclipse.jetty.server.handler.AbstractHandler;
import org.eclipse.jetty.unixdomain.server.UnixDomainServerConnector;
import org.slf4j.LoggerFactory;

import java.io.*;
import java.net.UnixDomainSocketAddress;
import java.nio.channels.Channels;
import java.nio.channels.SocketChannel;
import java.nio.file.*;
import java.time.Duration;
import java.util.concurrent.*;

final class TeamGateway extends AbstractHandler implements AutoCloseable {
    private final Server server = new Server();
    private final Telemetry telemetry;
    private final ScheduledExecutorService deadlines = Executors.newSingleThreadScheduledExecutor();

    private static final class Listener extends UnixDomainServerConnector {
        final TeamSession session;

        Listener(Server server, TeamSession session) {
            super(server, 1, 1, new HttpConnectionFactory());
            this.session = session;
            setUnixDomainPath(session.dir.resolve("team.sock"));
            setIdleTimeout(Duration.ofMinutes(30).toMillis());
        }
    }

    TeamGateway(Telemetry telemetry) throws Exception {
        this.telemetry = telemetry;
        server.setHandler(this);
        server.start();
    }

    AutoCloseable listen(TeamSession session) throws Exception {
        var connector = new Listener(server, session);
        Files.deleteIfExists(connector.getUnixDomainPath());
        server.addConnector(connector);
        try {
            connector.start();
        } catch (Exception e) {
            server.removeConnector(connector);
            throw e;
        }
        return () -> {
            connector.stop();
            server.removeConnector(connector);
        };
    }

    @Override
    public void handle(
            String target, Request request, HttpServletRequest req, HttpServletResponse res) {
        request.setHandled(true);
        var session = ((Listener) request.getHttpChannel().getConnector()).session;
        try {
            if (!req.getMethod().equals("POST")) {
                res.setStatus(405);
                return;
            }
            if (target.equals("/changed")) {
                session.changed();
                res.setStatus(204);
                return;
            }
            var parts = target.split("/", 4);
            if (parts.length < 3
                    || !TeamMcp.ROLES.contains(parts[2])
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
                    if (!rpc.isObject()) res.setStatus(400);
                    else if (!rpc.has("id")) res.setStatus(202);
                    else {
                        res.setContentType("application/json");
                        JSON.writeValue(res.getOutputStream(), session.mcp.respond(role, rpc));
                    }
                }
                case "model" -> {
                    if (parts.length != 4
                            || !(parts[3].equals("v1/messages")
                                    || parts[3].equals("v1/messages/count_tokens"))) {
                        res.setStatus(404);
                        return;
                    }
                    telemetry.proxy(session.id(), role, "/" + parts[3], in.readAllBytes(), res);
                }
                default -> res.setStatus(404);
            }
        } catch (JsonProcessingException | ApiError e) {
            res.setStatus(400);
        } catch (Exception e) {
            LoggerFactory.getLogger(TeamGateway.class).error("团队网关请求失败 {}", session.id(), e);
            res.setStatus(502);
        }
    }

    private String exchange(Path socket, byte[] data, int seconds) throws IOException {
        try (var channel = SocketChannel.open(UnixDomainSocketAddress.of(socket))) {
            var timeout =
                    deadlines.schedule(
                            () -> {
                                channel.close();
                                return null;
                            },
                            seconds,
                            TimeUnit.SECONDS);
            try {
                Channels.newOutputStream(channel).write(data);
                return new BufferedReader(Channels.newReader(channel, UTF_8)).readLine();
            } finally {
                timeout.cancel(false);
            }
        }
    }

    void launch(Path dir, String command) throws IOException {
        var response =
                exchange(
                        dir.getParent().resolve("launch.sock"),
                        (command + "\n").getBytes(UTF_8),
                        45);
        if (!"ready".equals(response)) throw new IOException("团队沙箱操作失败");
    }

    void command(Path dir, String action, Object params) throws IOException {
        byte[] body = JSON.writeValueAsBytes(params);
        var request = new ByteArrayOutputStream();
        request.write(
                ("POST /"
                                + action
                                + " HTTP/1.1\r\n"
                                + "Host: sandbox\r\n"
                                + "Connection: close\r\n"
                                + "Content-Type: application/json\r\n"
                                + "Content-Length: "
                                + body.length
                                + "\r\n\r\n")
                        .getBytes(US_ASCII));
        request.write(body);
        var response = exchange(dir.resolve("control.sock"), request.toByteArray(), 65);
        if (response == null || !response.matches("HTTP/1[.][01] [23][0-9]{2}.*"))
            throw new IOException("CCCC " + action + ": " + response);
    }

    @Override
    public void close() throws Exception {
        deadlines.shutdownNow();
        server.stop();
    }
}
