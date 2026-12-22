package cn.byfragments.resume.team.service;

import cn.byfragments.resume.account.User;
import cn.byfragments.resume.document.dto.SavedVersion;
import cn.byfragments.resume.document.entity.Version;
import cn.byfragments.resume.document.service.DocumentService;
import cn.byfragments.resume.parsing.PageQueue;
import cn.byfragments.resume.render.Renderer;
import cn.byfragments.resume.revision.Drafts;
import cn.byfragments.resume.team.data.TeamData;
import cn.byfragments.resume.team.data.TeamMapper;
import cn.byfragments.resume.team.sandbox.SandboxClient;

import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.context.request.RequestAttributes;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

@Service
@EnableScheduling
@RequiredArgsConstructor
public final class TeamService {
    private final DocumentService store;
    private final TeamMapper mapper;
    private final Renderer renderer;
    private final SandboxClient sandbox;
    private final PageQueue queue;
    @Value("${TEAM_BRIDGE_DIR:/bridge}") private Path root;
    private final Map<String, TeamSession> sessions = new ConcurrentHashMap<>();

    public TeamSession owned(User user, UUID id, RequestAttributes request) {
        var version = store.version(user.id(), id);
        return sessions.compute(id.toString(), (key, existing) -> {
            if (existing != null) return existing.hold(request);
            var dir = root.resolve(key);
            return new TeamSession(dir, new TeamData(mapper, key), new Drafts(version, renderer, store, dir),
                    renderer.path(version.storageKey()), sandbox).hold(request);
        });
    }

    @Scheduled(fixedDelayString = "PT5M", initialDelayString = "PT5M")
    void reap() throws IOException {
        if (sessions.isEmpty()) return;
        long before = System.nanoTime();
        var running = Set.of(sandbox.launch(root, "list").split(" "));
        for (var id : sessions.keySet()) {
            if (!running.contains("resume-team-" + id))
                sessions.computeIfPresent(id, (key, team) -> team.retire(before) ? null : team);
        }
    }

    public SavedVersion commit(TeamSession team, String revision) throws IOException {
        var created = team.drafts.commit(revision);
        team.changed(TeamSession.Part.DRAFT);
        queue.queuePages(created.uploadedVersionId(), created.pages().size());
        return created;
    }

    @EventListener
    void pageChanged(PageQueue.Changed event) {
        var team = sessions.get(event.versionId());
        if (team != null) team.changed(TeamSession.Part.LOCATIONS);
    }

    public void release(Version version) throws IOException {
        var id = version.id().toString();
        var dir = root.resolve(id);
        var team = sessions.remove(id);
        var drafts = team == null ? new Drafts(version, renderer, store, dir) : team.drafts;
        if (team != null) team.close();
        try {
            if (Files.exists(dir)) sandbox.launch(root, "purge " + id);
        } finally {
            drafts.release();
        }
    }
}
