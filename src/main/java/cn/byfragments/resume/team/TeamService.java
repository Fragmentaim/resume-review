package cn.byfragments.resume.team;

import cn.byfragments.resume.account.User;
import cn.byfragments.resume.document.dto.SavedVersion;
import cn.byfragments.resume.document.entity.Version;
import cn.byfragments.resume.document.service.DocumentService;
import cn.byfragments.resume.parsing.PageQueue;
import cn.byfragments.resume.render.Renderer;
import cn.byfragments.resume.revision.Drafts;

import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

@Service
@RequiredArgsConstructor
public final class TeamService {
    private final DocumentService store;
    private final TeamMapper mapper;
    private final Renderer renderer;
    private final SandboxClient sandbox;
    private final PageQueue queue;
    @Value("${TEAM_BRIDGE_DIR:/bridge}") private Path root;
    private final Map<String, TeamSession> sessions = new ConcurrentHashMap<>();

    TeamSession owned(User user, UUID id) {
        var version = store.version(user.id(), id);
        return sessions.computeIfAbsent(id.toString(), key -> {
            var dir = root.resolve(key);
            return new TeamSession(dir, new TeamData(mapper, key), new Drafts(version, renderer, store, dir),
                    renderer.path(version.storageKey()), sandbox);
        });
    }

    SavedVersion commit(TeamSession team, String revision) throws IOException {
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

    public void release(Version version) throws Exception {
        var id = version.id().toString();
        var dir = root.resolve(id);
        var team = sessions.remove(id);
        var drafts = team == null ? new Drafts(version, renderer, store, dir) : team.drafts;
        try {
            if (team != null) team.close();
        } finally {
            purge(dir, drafts);
        }
    }

    private void purge(Path dir, Drafts drafts) throws IOException {
        try {
            if (Files.exists(dir)) sandbox.launch(dir, "purge " + dir.getFileName());
        } finally {
            drafts.release();
        }
    }
}
