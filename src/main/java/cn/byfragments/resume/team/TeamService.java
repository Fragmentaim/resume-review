package cn.byfragments.resume.team;

import cn.byfragments.resume.account.User;
import cn.byfragments.resume.document.entity.Version;
import cn.byfragments.resume.document.service.DocumentService;
import cn.byfragments.resume.observability.Telemetry;
import cn.byfragments.resume.parsing.PageQueue;
import cn.byfragments.resume.render.Renderer;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;

import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.UUID;

@Service
public final class TeamService {
    private final DocumentService store;
    private final TeamMapper mapper;
    private final Renderer renderer;
    private final Telemetry telemetry;
    private final TeamGateway gateway;
    private final Path root;
    private final Map<String, TeamSession> sessions = new ConcurrentHashMap<>();

    TeamService(DocumentService store, TeamMapper mapper, Renderer renderer, Telemetry telemetry,
          TeamGateway gateway, @Value("${TEAM_BRIDGE_DIR:/bridge}") Path root) {
        this.store = store;
        this.mapper = mapper;
        this.renderer = renderer;
        this.telemetry = telemetry;
        this.gateway = gateway;
        this.root = root;
    }

    TeamSession owned(User user, UUID id) {
        return session(store.version(user.id(), id));
    }

    private TeamSession session(Version version) {
        return sessions.computeIfAbsent(version.id().toString(), id -> new TeamSession(
            version, root.resolve(id), new TeamData(mapper, id), store, gateway, renderer, telemetry));
    }

    @EventListener
    void pageChanged(PageQueue.Changed event) {
        var team = sessions.get(event.versionId());
        if (team != null) team.changed(TeamSession.Part.LOCATIONS);
    }

    public void release(Version version) throws Exception {
        var team = session(version);
        sessions.remove(version.id().toString());
        team.release();
    }
}
