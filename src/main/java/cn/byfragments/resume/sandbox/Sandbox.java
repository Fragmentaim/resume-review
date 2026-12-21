package cn.byfragments.resume.sandbox;

import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.servlet.http.*;
import org.eclipse.jetty.server.*;
import org.eclipse.jetty.server.handler.AbstractHandler;
import org.eclipse.jetty.unixdomain.server.UnixDomainServerConnector;

import java.io.*;
import java.net.*;
import java.nio.ByteBuffer;
import java.nio.channels.*;
import java.nio.file.*;
import java.util.concurrent.*;
import static cn.byfragments.resume.sandbox.Cccc.JSON;
import static java.nio.charset.StandardCharsets.UTF_8;

public final class Sandbox extends AbstractHandler {
    private final Cccc cccc;
    private final Transcript transcript=new Transcript();

    Sandbox(Cccc cccc) { this.cccc=cccc; }

    public static void main(String[] args) throws Exception {
        if (args.length==2 && args[0].equals("hook")) {
            callHook(args[1]);
            return;
        }
        try (var bridge=new Bridge(); var cccc=new Cccc()) {
            var handler=new Sandbox(cccc);
            var server=new Server();
            var control=new UnixDomainServerConnector(server);
            var socket=Path.of("/bridge/control.sock");
            Files.deleteIfExists(socket);
            control.setUnixDomainPath(socket);
            server.addConnector(control);
            server.setHandler(handler);
            Thread main=Thread.currentThread();
            var shutdown=new Thread(()->{
                main.interrupt();
                try { main.join(22000); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            });
            Runtime.getRuntime().addShutdownHook(shutdown);
            try {
                server.start();
                new History(cccc,handler.transcript).run();
            } catch (InterruptedException e) {
                System.err.println("团队正在停止");
            } finally {
                server.stop();
                Files.deleteIfExists(socket);
            }
        }
    }

    private static void callHook(String role) throws IOException {
        long pid=ProcessHandle.current().parent().orElseThrow().pid();
        try (var conn=SocketChannel.open(UnixDomainSocketAddress.of("/bridge/control.sock"))) {
            byte[] body=System.in.readAllBytes();
            var out=Channels.newOutputStream(conn);
            out.write(("POST /hook/"+role+"/"+pid+" HTTP/1.1\r\nHost: sandbox\r\nConnection: close\r\nContent-Length: "+
                body.length+"\r\n\r\n").getBytes(UTF_8));
            out.write(body);
            var line=new BufferedReader(Channels.newReader(conn,UTF_8)).readLine();
            if (line!=null && line.startsWith("HTTP/1.1 200 "))
                System.out.println("{\"hookSpecificOutput\":{\"hookEventName\":\"PreToolUse\",\"permissionDecision\":\"allow\"}}");
            else if (line==null || !line.startsWith("HTTP/1.1 204 ")) {
                System.err.println("请按角色权限访问工作区文件");
                System.exit(2);
            }
        } catch (IOException e) {
            System.err.println(e);
            System.exit(2);
        }
    }

    @Override public void handle(String path, Request request, HttpServletRequest req, HttpServletResponse res) throws IOException {
        request.setHandled(true);
        try {
            if (path.startsWith("/hook/")) {
                var parts=path.split("/");
                if (parts.length!=4 || !Cccc.ROLES.contains(parts[2])) { res.setStatus(400); return; }
                boolean allow=Hooks.handle(parts[2],Long.parseLong(parts[3]),(ObjectNode)JSON.readTree(req.getInputStream()));
                res.setStatus(allow?200:204);
                return;
            }
            switch (req.getMethod()+" "+path) {
                case "GET /activity" -> reply(res,transcript.snapshot());
                case "GET /members" -> reply(res,cccc.members());
                case "GET /messages" -> reply(res,cccc.messages());
                case "POST /send" -> { cccc.send(JSON.readTree(req.getInputStream())); res.setStatus(204); }
                case "POST /stop" -> { cccc.stop(); res.setStatus(204); }
                default -> res.setStatus(404);
            }
        } catch (SecurityException denied) { res.setStatus(403); }
        catch (IOException e) { System.err.println(e); res.setStatus(502); }
    }

    private static void reply(HttpServletResponse res,Object data) throws IOException {
        res.setContentType("application/json");
        JSON.writeValue(res.getOutputStream(),data);
    }
}
