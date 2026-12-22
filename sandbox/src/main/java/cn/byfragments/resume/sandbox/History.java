package cn.byfragments.resume.sandbox;

import static cn.byfragments.resume.sandbox.Cccc.JSON;
import static java.nio.file.StandardCopyOption.*;
import static java.nio.file.StandardWatchEventKinds.*;

import com.fasterxml.jackson.databind.JsonNode;

import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;

@Component
record History(Cccc c, Transcript transcript, CallbackClient callbacks, TeamSettings settings) {
    private static final System.Logger LOG = System.getLogger(History.class.getName());

    private void publish() throws IOException {
        var working = new ArrayList<String>();
        for (var actor : c.members()) {
            if (actor.path("running").asBoolean()
                    && actor.path("effective_working_state").asText().equals("working"))
                working.add(actor.path("id").asText());
        }
        var snapshot = Map.of(
                "messages", c.messages(),
                "activity", transcript.snapshot(),
                "working", working,
                "tasks", c.tasks());
        var temp = Path.of("/bridge/history.tmp");
        Files.write(
                temp,
                JSON.writeValueAsBytes(snapshot),
                LinkOption.NOFOLLOW_LINKS,
                StandardOpenOption.CREATE,
                StandardOpenOption.TRUNCATE_EXISTING);
        Files.move(temp, Path.of("/bridge/history.json"), ATOMIC_MOVE, REPLACE_EXISTING);
        callbacks.changed();
    }

    private void reportStop(JsonNode row) {
        if (!row.path("kind").asText().equals("actor.stop")) return;
        var data = row.path("data");
        var event = JSON.createObjectNode().put("hook_event_name", "ActorStop")
                .put("reason", data.path("reason").asText());
        if (data.hasNonNull("exit_code")) event.set("exit_code", data.get("exit_code"));
        callbacks.report(data.path("actor_id").asText(), event);
    }

    void run() throws Exception {
        var ledger = c.home.resolve("groups").resolve(c.group).resolve("ledger.jsonl");
        try (var watch = FileSystems.getDefault().newWatchService()) {
            ledger.getParent().register(watch, ENTRY_MODIFY);
            var stops = new JsonLines(ledger, Files.size(ledger));
            for (var role : Cccc.ROLES) {
                var dir = Files.createDirectories(Path.of("/state", role, "projects", "-work"));
                dir.register(watch, ENTRY_CREATE, ENTRY_MODIFY);
                try (var files = Files.list(dir)) {
                    for (var file : files.sorted().toList()) {
                        if (file.toString().endsWith(".jsonl")) transcript.update(file);
                    }
                }
            }
            publish();
            long idle = settings.idleTimeout().toNanos();
            long deadline = System.nanoTime() + idle;
            while (true) {
                var key = watch.poll(deadline - System.nanoTime(), TimeUnit.NANOSECONDS);
                if (key == null) {
                    c.stop();
                    return;
                }
                var changes = pendingChanges(watch, key, ledger);
                if (changes.isEmpty()) continue;
                deadline = System.nanoTime() + idle;
                for (var file : changes) {
                    try {
                        if (file.equals(ledger)) stops.read(this::reportStop);
                        else transcript.update(file);
                    } catch (IOException e) {
                        LOG.log(System.Logger.Level.ERROR, "读取团队事件失败 " + file, e);
                    }
                }
                try {
                    publish();
                } catch (IOException e) {
                    LOG.log(System.Logger.Level.ERROR, "刷新团队记录失败", e);
                }
            }
        }
    }

    static Set<Path> pendingChanges(WatchService watch, WatchKey first, Path ledger) throws IOException {
        var keys = new ArrayList<WatchKey>();
        for (var key = first; key != null; key = watch.poll()) keys.add(key);
        var changes = new LinkedHashSet<Path>();
        for (var key : keys) {
            var dir = (Path) key.watchable();
            for (var event : key.pollEvents()) {
                if (event.kind() == OVERFLOW) throw new IOException("团队事件队列溢出");
                var file = dir.resolve((Path) event.context());
                if (dir.equals(ledger.getParent()) ? file.equals(ledger) : file.toString().endsWith(".jsonl"))
                    changes.add(file);
            }
            if (!key.reset()) throw new IOException("无法监听团队目录 " + dir);
        }
        return changes;
    }
}
