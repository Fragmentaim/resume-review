package cn.byfragments.resume.sandbox;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;

import org.springframework.stereotype.Component;

import java.io.*;
import java.net.UnixDomainSocketAddress;
import java.nio.channels.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;

@Component
final class Cccc implements AutoCloseable {
    static final ObjectMapper JSON = new ObjectMapper();
    static final List<String> ROLES = List.of("advisor", "editor", "designer", "reviewer");
    private static final List<String> TITLES = List.of("简历顾问", "简历编辑师", "视觉设计师", "质量审查员");
    private final ScheduledExecutorService deadlines = Executors.newSingleThreadScheduledExecutor();
    private final UnixDomainSocketAddress address;
    final Path home = Path.of(System.getenv("CCCC_HOME"));
    final String group;

    Cccc(TeamSettings settings) throws Exception {
        daemon("start");
        var addr = JSON.readTree(home.resolve("daemon/ccccd.addr.json").toFile());
        address = UnixDomainSocketAddress.of(addr.get("path").asText());
        var groups = request("group_list", Map.of()).path("groups");
        if (groups.size()>1) throw new IOException("工作区包含多个团队");
        var team = groups.isEmpty() ? request("group_create", Map.of("title","简评")) : groups.get(0);
        group = team.get("group_id").asText();
        if (!groups.isEmpty()) stop();
        request("attach", Map.of("group_id",group,"path","/work","by","user"));
        var actors=members();
        for (int i=0;i<ROLES.size();i++) {
            String role=ROLES.get(i);
            if (i<actors.size() && !role.equals(actors.get(i).path("id").asText()))
                throw new IOException("成员配置不一致");
            register(i<actors.size() ? "actor_update":"actor_add",role,TITLES.get(i), settings);
        }
    }

    private static void daemon(String action) throws Exception {
        var p=new ProcessBuilder("cccc","daemon",action).inheritIO().start();
        if (p.waitFor()!=0) throw new IOException("cccc daemon "+action+" failed");
    }

    @Override public void close() throws Exception {
        deadlines.shutdownNow();
        daemon("stop");
    }

    private JsonNode request(String op,Object args) throws IOException {
        try (var socket=SocketChannel.open(address)) {
            var alarm=deadlines.schedule(()->{ socket.close(); return null; },60,TimeUnit.SECONDS);
            try {
                var out=Channels.newOutputStream(socket);
                out.write(JSON.writeValueAsBytes(Map.of("v",1,"op",op,"args",args)));
                out.write('\n');
                var response=JSON.readTree(Channels.newInputStream(socket));
                if (response==null || !response.path("ok").asBoolean())
                    throw new IOException("CCCC "+op+" failed: "+(response==null ? "EOF" : response.path("error")));
                return response.path("result");
            } finally { alarm.cancel(false); }
        }
    }

    private void register(String op,String role,String title, TeamSettings settings) throws IOException {
        String dir="/roles/"+role;
        var state=Files.createDirectories(Path.of("/state",role));
        var config=state.resolve(".claude.json");
        if (Files.notExists(config)) Files.writeString(config,
            "{\"hasCompletedOnboarding\":true,\"projects\":{\"/work\":{\"hasTrustDialogAccepted\":true}}}");
        String tools="Read,Glob,Grep,Skill";
        if (role.equals("designer") || role.equals("editor")) tools+=",Write,Edit";
        var command=List.of("claude","--add-dir",dir,"--mcp-config",dir+"/.mcp.json",
            "--append-system-prompt-file",dir+"/CLAUDE.md","--tools",tools,"--settings",Hooks.settings(role));
        Map<String,String> env = new LinkedHashMap<>();
        for (String key:List.of("ANTHROPIC_MODEL","ANTHROPIC_DEFAULT_OPUS_MODEL","ANTHROPIC_DEFAULT_SONNET_MODEL"))
            env.put(key,settings.model());
        env.put("ANTHROPIC_DEFAULT_HAIKU_MODEL",settings.smallModel());
        env.put("CLAUDE_CODE_SUBAGENT_MODEL",settings.smallModel());
        env.put("CLAUDE_CODE_EFFORT_LEVEL",settings.effort());
        env.put("CLAUDE_CODE_MAX_OUTPUT_TOKENS",String.valueOf(settings.maxOutputTokens()));
        env.put("CLAUDE_CODE_AUTO_COMPACT_WINDOW",String.valueOf(settings.compactWindow()));
        env.put("CLAUDE_CONFIG_DIR",state.toString());
        env.put("TEAM_TOKEN", settings.token().toString());
        env.put("ANTHROPIC_AUTH_TOKEN", settings.token().toString());
        env.put("ANTHROPIC_BASE_URL",settings.gateway() + "/model/" + role);
        env.put("CLAUDE_CODE_DISABLE_NONESSENTIAL_TRAFFIC","1");
        env.put("DISABLE_AUTOUPDATER","1");
        env.put("ENABLE_TOOL_SEARCH","false");
        String version = System.getenv("TEAM_VERSION");
        if (version != null) {
            env.put("CLAUDE_CODE_ENABLE_TELEMETRY","1");
            env.put("CLAUDE_CODE_ENHANCED_TELEMETRY_BETA","1");
            env.put("OTEL_SERVICE_NAME","resume-review");
            env.put("OTEL_TRACES_EXPORTER","otlp");
            env.put("OTEL_METRICS_EXPORTER","otlp");
            env.put("OTEL_LOGS_EXPORTER","otlp");
            env.put("OTEL_EXPORTER_OTLP_ENDPOINT","http://collector:4318");
            env.put("OTEL_EXPORTER_OTLP_PROTOCOL","http/protobuf");
            env.put("OTEL_EXPORTER_OTLP_LOGS_PROTOCOL","http/json");
            env.put("OTEL_LOG_ASSISTANT_RESPONSES","1");
            env.put("OTEL_RESOURCE_ATTRIBUTES","version.id="+version+",agent="+role);
            env.put("OTEL_EXPORTER_OTLP_LOGS_ENDPOINT",settings.gateway()+"/v1/logs");
            env.put("OTEL_EXPORTER_OTLP_LOGS_HEADERS","Authorization=Bearer "+settings.token());
        }
        request(op,Map.of("group_id",group,"actor_id",role,"title",title,"by","user",
            "runtime","claude","command",command,"env",env));
    }

    private List<ObjectNode> project(String op,String key,List<String> fields) throws IOException {
        var data=op.equals("ledger_search") ? Map.of("group_id",group,"kind","chat","limit",200)
            : Map.of("group_id",group);
        var result=new ArrayList<ObjectNode>();
        for (var n:request(op,data).path(key)) result.add(((ObjectNode)n).retain(fields));
        return result;
    }

    List<ObjectNode> members() throws IOException {
        return project("actor_list","actors", List.of("id","enabled","running","effective_working_state"));
    }

    List<ObjectNode> tasks() throws IOException {
        return project("task_list","tasks", List.of("id","title","status","assignee","waiting_on","open_blocked_by"));
    }

    List<ObjectNode> messages() throws IOException {
        var events=project("ledger_search","events",List.of("id","by","ts","data"));
        for (var event:events) {
            var d=((ObjectNode)event.get("data")).retain("text","to","message_mode","reply_to","question","answer");
            if (d.get("question") instanceof ObjectNode q) {
                q.retain("context","prompt","options");
                for (var option:q.path("options")) ((ObjectNode)option).retain("id","label","consequence");
                d.put("text",q.path("prompt").asText());
            }
            if (d.get("answer") instanceof ObjectNode a) a.retain("option_id","text");
        }
        return events;
    }

    void send(JsonNode m) throws IOException {
        var data=JSON.createObjectNode().put("group_id",group).put("by","user").put("client_id",m.path("id").asText());
        String reply=m.path("reply").asText("");
        String text=m.path("text").asText("");
        if (reply.isEmpty()) {
            data.put("text",text).put("message_mode","send").putArray("to").add(m.path("role").asText());
            request("send",data);
        } else {
            var answer=data.put("source_event_id",reply).putObject("answer").put("v",1);
            String option=m.path("option").asText("");
            if (option.isEmpty()) answer.put("text",text);
            else answer.put("option_id",option);
            request("reply_request_answer",data);
        }
    }

    void stop() throws IOException {
        request("group_stop",Map.of("group_id",group,"by","user"));
    }
}
