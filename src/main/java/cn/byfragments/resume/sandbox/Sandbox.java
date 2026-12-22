package cn.byfragments.resume.sandbox;

import static cn.byfragments.resume.sandbox.Cccc.JSON;

import com.fasterxml.jackson.databind.node.ObjectNode;

import jakarta.servlet.http.*;

import org.eclipse.jetty.server.*;
import org.eclipse.jetty.server.handler.AbstractHandler;

import java.io.IOException;
import java.net.InetAddress;
import java.util.Objects;

public final class Sandbox extends AbstractHandler {
    static final String TOKEN = Objects.requireNonNull(System.getenv("TEAM_TOKEN"));
    static final String GATEWAY = "http://jianping-gateway:9741";
    private final Cccc cccc;
    private final Transcript transcript = new Transcript();

    Sandbox(Cccc cccc) { this.cccc = cccc; }

    public static void main(String[] args) throws Exception {
        try (var cccc = new Cccc()) {
            var handler = new Sandbox(cccc);
            var server = new Server(9742);
            server.setHandler(handler);

            Thread main = Thread.currentThread();
            var shutdown = new Thread(() -> {
                main.interrupt();
                try {
                    main.join(22_000);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            });
            Runtime.getRuntime().addShutdownHook(shutdown);

            try {
                server.start();
                new History(cccc, handler.transcript).run();
            } catch (InterruptedException e) {
                System.err.println("团队正在停止");
            } finally {
                server.stop();
            }
        }
    }

    @Override
    public void handle(String path, Request request, HttpServletRequest req, HttpServletResponse res) throws IOException {
        request.setHandled(true);
        try {
            if (path.startsWith("/hook/")) {
                if (!req.getMethod().equals("POST") || !InetAddress.getByName(req.getRemoteAddr()).isLoopbackAddress())
                    throw new SecurityException();
                var parts = path.split("/");
                if (parts.length != 4 || !Cccc.ROLES.contains(parts[2])) { res.setStatus(400); return; }
                boolean allow = Hooks.handle(parts[2], Long.parseLong(parts[3]),
                        (ObjectNode) JSON.readTree(req.getInputStream()));
                res.setStatus(allow ? 200 : 204);
                return;
            }
            if (!("Bearer " + TOKEN).equals(req.getHeader("Authorization"))) {
                res.setStatus(401);
                return;
            }
            switch (req.getMethod() + " " + path) {
                case "GET /activity" -> reply(res, transcript.snapshot());
                case "GET /members" -> reply(res, cccc.members());
                case "GET /messages" -> reply(res, cccc.messages());
                case "POST /send" -> { cccc.send(JSON.readTree(req.getInputStream())); res.setStatus(204); }
                case "POST /stop" -> { cccc.stop(); res.setStatus(204); }
                default -> res.setStatus(404);
            }
        } catch (SecurityException denied) {
            res.setStatus(403);
        } catch (IOException e) {
            System.err.println(e);
            res.setStatus(502);
        }
    }

    private static void reply(HttpServletResponse res, Object data) throws IOException {
        res.setContentType("application/json");
        JSON.writeValue(res.getOutputStream(), data);
    }
}
