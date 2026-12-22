package cn.byfragments.resume.sandbox;

import static cn.byfragments.resume.sandbox.Cccc.JSON;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

@Component
final class Hooks {
    private final RestClient client;

    Hooks(TeamSettings settings) {
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(1000);
        factory.setReadTimeout(3000);
        client = RestClient.builder().baseUrl(settings.gateway()).requestFactory(factory)
                .defaultHeaders(h -> h.setBearerAuth(settings.token().toString())).build();
    }

    private final Set<Long> sessions=ConcurrentHashMap.newKeySet();
    private static final Set<String> files=Set.of("Read","Write","Edit","Glob","Grep");

    static String settings(String role) throws IOException {
        var hooks=JSON.createObjectNode();
        for (String name: List.of("SessionStart","SessionEnd","PreToolUse")) {
            var hook = hooks.putArray(name).addObject();
            if (name.equals("PreToolUse")) hook.put("matcher", String.join("|", files));
            hook.putArray("hooks").addObject().put("type","command")
                .put("command","exec /usr/local/bin/sandbox hook "+role);
        }
        return JSON.writeValueAsString(Map.of("hooks",hooks));
    }

    static boolean allowed(String role,String session,String tool,JsonNode input) {
        boolean search=tool.equals("Glob") || tool.equals("Grep");
        if (tool.equals("Glob")) {
            String pattern=input.path("pattern").asText();
            if (pattern.isBlank() || Path.of(pattern).isAbsolute() || Path.of(pattern).normalize().startsWith(".."))
                return false;
        }
        var path=Path.of("/work").resolve(input.path(search?"path":"file_path").asText()).normalize();
        if (search || tool.equals("Read")) {
            if (path.startsWith("/work")) return true;
            return !search && session.matches("[A-Za-z0-9_-]+") &&
                path.startsWith(Path.of("/state",role,"projects","-work",session,"tool-results"));
        }
        return (role.equals("editor") || role.equals("designer")) &&
            (path.startsWith("/work/tmp") || path.equals(Path.of("/work/draft/resume.html"))
              || role.equals("designer") && path.equals(Path.of("/work/draft/resume.css")));
    }

    boolean handle(String role,long pid,ObjectNode event) {
        String kind=event.path("hook_event_name").asText();
        String tool=event.path("tool_name").asText();
        String session=event.path("session_id").asText();
        boolean fileCheck=kind.equals("PreToolUse") && files.contains(tool);
        boolean denied=fileCheck && !allowed(role,session,tool,event.path("tool_input"));
        event.retain("hook_event_name","session_id","tool_name","tool_use_id","reason").put("pid",pid);
        if (denied) event.put("reason","file_access");
        if (kind.equals("SessionEnd")) sessions.remove(pid);
        if (kind.equals("SessionStart") && sessions.add(pid)) {
            ProcessHandle.of(pid).ifPresent(process -> process.onExit().thenRun(()->{
                var exit=JSON.createObjectNode().put("hook_event_name","ProcessExit").put("pid",pid).put("session_id",session);
                if (sessions.remove(pid)) exit.put("reason","missing_session_end");
                oom(exit);
                report(role,exit);
            }));
        }
        if (!kind.equals("PreToolUse") || denied) report(role,event);
        if (denied) throw new SecurityException("仅允许在本工作区内按角色权限读写文件");
        return fileCheck;
    }

    static void oom(ObjectNode event) {
        try {
            for (var line:Files.readAllLines(Path.of("/sys/fs/cgroup/memory.events")))
                if (line.startsWith("oom_kill ")) event.put("oom_kill_total",Long.parseLong(line.substring(9)));
        } catch(IOException e) { System.err.println(e); }
    }

    void changed() { post("/changed",null); }
    void report(String role,ObjectNode event) { post("/runtime/"+role,event); }

    private void post(String path, ObjectNode payload) {
        try {
            var request = client.post().uri(path);
            if (payload != null) request.contentType(MediaType.APPLICATION_JSON).body(payload.toString());
            request.retrieve().toBodilessEntity();
        } catch (RestClientException e) {
            System.getLogger(Hooks.class.getName()).log(System.Logger.Level.ERROR, "上报失败 " + path, e);
        }
    }
}
