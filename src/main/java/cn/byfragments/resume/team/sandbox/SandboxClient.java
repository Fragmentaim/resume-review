package cn.byfragments.resume.team.sandbox;

import static java.nio.charset.StandardCharsets.UTF_8;

import cn.byfragments.resume.team.service.TeamSession;

import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.io.*;
import java.net.UnixDomainSocketAddress;
import java.nio.channels.Channels;
import java.nio.channels.SocketChannel;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.*;

@Component
public final class SandboxClient implements AutoCloseable {
    private final RestClient client;
    private final ConcurrentMap<String, TeamSession> sessions = new ConcurrentHashMap<>();
    private final ScheduledExecutorService deadlines = Executors.newSingleThreadScheduledExecutor();

    SandboxClient() {
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(5));
        factory.setReadTimeout(Duration.ofSeconds(65));
        client = RestClient.builder().requestFactory(factory).build();
    }

    TeamSession session(String authorization) {
        return authorization == null ? null : sessions.get(authorization);
    }

    public Runnable register(TeamSession session) {
        var key = "Bearer " + session.token();
        sessions.put(key, session);
        return () -> sessions.remove(key, session);
    }

    public String launch(Path root, String command) throws IOException {
        var socket = root.resolve("launch.sock");
        try (var channel = SocketChannel.open(UnixDomainSocketAddress.of(socket))) {
            var timeout = deadlines.schedule(() -> {
                channel.close();
                return null;
            }, 45, TimeUnit.SECONDS);
            try {
                Channels.newOutputStream(channel).write((command + "\n").getBytes(UTF_8));
                var response = new BufferedReader(Channels.newReader(channel, UTF_8)).readLine();
                if ("ready".equals(response)) return "";
                if (response != null && response.startsWith("ready ")) return response.substring(6);
                throw new IOException("团队沙箱操作失败");
            } finally {
                timeout.cancel(false);
            }
        }
    }

    public void command(TeamSession team, String action, Object params) throws IOException {
        try {
            client.post().uri("http://resume-team-" + team.id() + ":9742/" + action)
                    .headers(headers -> headers.setBearerAuth(team.token()))
                    .body(params).retrieve().toBodilessEntity();
        } catch (RestClientException e) {
            if (action.equals("stop") && (e.getCause() instanceof java.net.UnknownHostException
                    || e.getCause() instanceof java.net.ConnectException)) return;
            throw new IOException("团队指令失败 " + action, e);
        }
    }

    @Override
    public void close() {
        deadlines.shutdownNow();
    }
}
