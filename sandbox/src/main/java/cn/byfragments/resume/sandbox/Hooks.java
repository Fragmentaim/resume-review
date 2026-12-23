package cn.byfragments.resume.sandbox;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

import static cn.byfragments.resume.sandbox.Cccc.JSON;

@Component
final class Hooks {
    private static final Set<String> FILES = Set.of("Read", "Write", "Edit", "Glob", "Grep");
    private final Set<Long> activePids = ConcurrentHashMap.newKeySet();
    private final CallbackClient callbacks;

    Hooks(CallbackClient callbacks) {
        this.callbacks = callbacks;
    }

    static String settings(String role) throws IOException {
        var command = List.of(Map.of("type", "command", "command", "exec /usr/local/bin/sandbox hook " + role));
        var lifecycle = List.of(Map.of("hooks", command));
        var files = List.of(Map.of("matcher", String.join("|", FILES), "hooks", command));
        return JSON.writeValueAsString(Map.of("hooks", Map.of(
                "SessionStart", lifecycle, "SessionEnd", lifecycle, "PreToolUse", files)));
    }

    static boolean allowed(String role, String session, String tool, JsonNode input) {
        boolean search = tool.equals("Glob") || tool.equals("Grep");
        if (tool.equals("Glob")) {
            String pattern = input.path("pattern").asText();
            if (pattern.isBlank() || Path.of(pattern).isAbsolute() || Path.of(pattern).normalize().startsWith(".."))
                return false;
        }
        var path = Path.of("/work").resolve(input.path(search ? "path" : "file_path").asText()).normalize();
        if (search || tool.equals("Read")) {
            if (path.startsWith("/work")) return true;
            return !search && session.matches("[A-Za-z0-9_-]+")
                    && path.startsWith(Path.of("/state", role, "projects", "-work", session, "tool-results"));
        }
        boolean editable = path.startsWith("/work/tmp") || path.equals(Path.of("/work/draft/resume.html"));
        return switch (role) {
            case "editor" -> editable;
            case "designer" -> editable || path.equals(Path.of("/work/draft/resume.css"));
            default -> false;
        };
    }

    boolean handle(String role, long pid, ObjectNode event) {
        String kind = event.path("hook_event_name").asText();
        String session = event.path("session_id").asText();
        boolean beforeTool = kind.equals("PreToolUse");
        if (beforeTool) {
            String tool = event.path("tool_name").asText();
            if (!FILES.contains(tool)) return false;
            if (allowed(role, session, tool, event.path("tool_input"))) return true;
            event.put("reason", "file_access");
        }
        if (kind.equals("SessionStart") && activePids.add(pid)) watchExit(role, pid, session);
        if (kind.equals("SessionEnd")) activePids.remove(pid);
        event.retain("hook_event_name", "session_id", "tool_name", "tool_use_id", "reason").put("pid", pid);
        callbacks.report(role, event);
        if (beforeTool) throw new SecurityException("仅允许在本工作区内按角色权限读写文件");
        return false;
    }

    private void watchExit(String role, long pid, String session) {
        ProcessHandle.of(pid).ifPresent(process -> process.onExit().thenRun(() -> {
            var exit = JSON.createObjectNode().put("hook_event_name", "ProcessExit")
                    .put("pid", pid).put("session_id", session);
            if (activePids.remove(pid)) exit.put("reason", "missing_session_end");
            callbacks.report(role, exit);
        }));
    }
}
