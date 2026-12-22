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
record History(Cccc c, Transcript transcript, Hooks hooks, TeamSettings settings) {
    private static final System.Logger LOG = System.getLogger(History.class.getName());

    private void save() throws IOException {
        var working = new ArrayList<String>();
        for (var actor : c.members()) {
            if (actor.path("running").asBoolean()
                    && actor.path("effective_working_state").asText().equals("working"))
                working.add(actor.path("id").asText());
        }
        var snapshot =
                Map.of(
                        "messages",
                        c.messages(),
                        "activity",
                        transcript.snapshot(),
                        "working",
                        working,
                        "tasks",
                        c.tasks());
        var temp = Path.of("/bridge/history.tmp");
        Files.write(
                temp,
                JSON.writeValueAsBytes(snapshot),
                LinkOption.NOFOLLOW_LINKS,
                StandardOpenOption.CREATE,
                StandardOpenOption.TRUNCATE_EXISTING);
        Files.move(temp, Path.of("/bridge/history.json"), ATOMIC_MOVE, REPLACE_EXISTING);
    }

    private void reportStop(JsonNode row) {
        if (!row.path("kind").asText().equals("actor.stop")) return;
        var data = row.path("data");
        var event =
                JSON.createObjectNode()
                        .put("hook_event_name", "ActorStop")
                        .put("reason", data.path("reason").asText());
        if (data.hasNonNull("exit_code")) event.set("exit_code", data.get("exit_code"));
        Hooks.oom(event);
        hooks.report(data.path("actor_id").asText(), event);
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
            save();
            hooks.changed();
            long deadline = System.nanoTime() + settings.idleTimeout().toNanos();
            while (true) {
                var key = watch.poll(deadline - System.nanoTime(), TimeUnit.NANOSECONDS);
                if (key == null) {
                    c.stop();
                    return;
                }
                var changes = new LinkedHashSet<Path>();
                for (var event : key.pollEvents()) {
                    if (event.kind() == OVERFLOW) throw new IOException("团队事件队列溢出");
                    var file = ((Path) key.watchable()).resolve((Path) event.context());
                    if (file.equals(ledger)
                            || (!file.getParent().equals(ledger.getParent())
                                    && file.toString().endsWith(".jsonl"))) changes.add(file);
                }
                if (!key.reset()) throw new IOException("无法监听团队目录 " + key.watchable());
                if (changes.isEmpty()) continue;
                deadline = System.nanoTime() + settings.idleTimeout().toNanos();
                for (var file : changes) {
                    try {
                        if (file.equals(ledger)) stops.read(this::reportStop);
                        else transcript.update(file);
                    } catch (IOException e) {
                        LOG.log(System.Logger.Level.ERROR, "读取团队事件失败 " + file, e);
                    }
                }
                try {
                    save();
                    hooks.changed();
                } catch (IOException e) {
                    LOG.log(System.Logger.Level.ERROR, "刷新团队记录失败", e);
                }
            }
        }
    }
}
