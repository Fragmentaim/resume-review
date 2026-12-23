package cn.byfragments.resume.observability;

import static cn.byfragments.resume.common.Api.*;

import com.aliyun.openservices.log.Client;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.logs.Logger;

import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.time.Instant;
import java.util.*;

@Component
@ConditionalOnExpression("!'${SLS_ENDPOINT:}'.isEmpty()")
final class SlsArchive implements AutoCloseable {
    private final String project, store, traces;
    private final Client client;
    private final Logger details;

    SlsArchive(Environment env, OpenTelemetry otel) {
        details = otel.getLogsBridge().get("resume.detail");
        if (env.getProperty("OTEL_EXPORTER_OTLP_TRACES_ENDPOINT", env.getProperty("OTEL_EXPORTER_OTLP_ENDPOINT","")).isBlank())
            throw new IllegalArgumentException("SLS 需要配置 OTLP 链路地址");
        traces = env.getRequiredProperty("SLS_TRACE_PROJECT");
        project = env.getRequiredProperty("SLS_PROJECT");
        store = env.getRequiredProperty("SLS_LOGSTORE");
        client = new Client(env.getRequiredProperty("SLS_ENDPOINT"), env.getRequiredProperty("SLS_ACCESS_KEY_ID"),
                env.getRequiredProperty("SLS_ACCESS_KEY_SECRET"));
    }

    void record(String run, String part, Object payload) {
        details.logRecordBuilder().setAttribute("lookup", lookup(run)).setAttribute("part", part)
                .setBody(JSON.valueToTree(payload).toString()).emit();
    }

    void request(String id, byte[] body) throws IOException {
        record(id, "input", prompt(JSON.readTree(body)));
    }

    static List<String> prompt(JsonNode request) {
        var messages = request.path("messages");
        var result = new ArrayList<String>();
        for (int i=messages.size()-1; i>=0; i--) {
            var msg = messages.get(i);
            if (!"user".equals(msg.path("role").asText())) continue;
            var content = msg.path("content");
            if (content.isTextual()) result.add(content.asText());
            for (var item:content) if ("text".equals(item.path("type").asText())) result.add(item.path("text").asText());
            break;
        }
        return result;
    }

    void responses(JsonNode batch) {
        for (var resource : batch.path("resourceLogs"))
            for (var scope : resource.path("scopeLogs"))
                for (var event : scope.path("logRecords")) {
                    if (!"claude_code.assistant_response".equals(event.at("/body/stringValue").asText())) continue;
                    var fields = new HashMap<String,String>();
                    for (var a : event.path("attributes"))
                        fields.put(a.path("key").asText(), a.at("/value/stringValue").asText());
                    if (fields.containsKey("request_id") && fields.containsKey("response"))
                        record(id(fields.get("request_id")), "output", fields.get("response"));
                }
    }

    private List<ObjectNode> rows(String db, String table, String query, int count) throws Exception {
        int now=(int)Instant.now().getEpochSecond();
        var result=client.GetLogs(db,table,now-604800,now+1,"",query,count,0,true);
        if (!result.IsCompleted()) throw new IOException("SLS 查询未完成");
        var rows=new ArrayList<ObjectNode>();
        for (var log:result.getLogs()) {
            var row=JSON.createObjectNode();
            for (var c:log.GetLogItem().GetLogContents()) row.put(c.GetKey(),c.GetValue());
            rows.add(row);
        }
        return rows;
    }

    JsonNode body(String run, String call) throws Exception {
        String key = lookup(run);
        var rows = rows(project, store, "(service:resume-review AND " + key + ") OR (msg:rrdetail AND run_id:\"" + run + "\")", 100);
        return detail(run, call, rows);
    }

    private static String lookup(String run) {
        return "rr" + run.replace("-", "");
    }

    static JsonNode detail(String run, String call, List<ObjectNode> rows) throws IOException {
        var result = JSON.createObjectNode();
        for (var row : rows) {
            if (!row.has("attribute")) continue;
            var attrs = JSON.readTree(row.get("attribute").asText());
            if (!lookup(run).equals(attrs.path("lookup").asText())) continue;
            String key = attrs.path("part").asText();
            if (key.equals(call)) return JSON.readTree(row.get("content").asText());
            if (key.equals("input") || key.equals("output")) result.set(key, JSON.readTree(row.get("content").asText()));
        }
        if (!result.isEmpty()) return result;
        return legacyDetail(run, call, rows);
    }

    private static JsonNode legacyDetail(String run, String call, List<ObjectNode> rows) throws IOException {
        var parts = new HashMap<String,List<ObjectNode>>();
        for (var row : rows) {
            if (run.equals(row.path("run_id").asText()))
                parts.computeIfAbsent(row.path("call_id").asText(), k -> new ArrayList<>()).add(row);
        }
        if (parts.containsKey(call)) return join(parts.get(call));
        var result = JSON.createObjectNode();
        for (var key : List.of("input", "output"))
            if (parts.containsKey(key)) result.set(key, join(parts.get(key)));
        if (result.isEmpty()) throw new IOException("SLS 正文未到达");
        return result;
    }

    private static JsonNode join(List<ObjectNode> rows) throws IOException {
        var chunks = new TreeMap<Integer,String>();
        int total = 0;
        for (var row : rows) {
            total = row.path("parts").asInt();
            chunks.put(row.path("part").asInt(), row.path("payload").asText());
        }
        if (total==0 || total!=chunks.size() || chunks.firstKey()!=0 || chunks.lastKey()!=total-1)
            throw new IOException("SLS 正文不完整");
        return JSON.readTree(String.join("",chunks.values()));
    }

    List<ObjectNode> recent() throws Exception {
        var result=new ArrayList<ObjectNode>();
        for (var row:rows(traces,"logstore-tracing","serviceName:\"resume-review\"",1000)) {
            var run = observation(row);
            if (run != null) result.add(run);
        }
        for (var row : rows(project, store, "service:resume-review AND rrapplication", 100)) {
            var attrs = JSON.readTree(row.path("attribute").asText("{}"));
            if ("rrapplication".equals(attrs.path("lookup").asText())) result.add(error(row, attrs));
        }
        result.sort(Comparator.comparingDouble(r -> -r.path("start").asDouble()));
        return result;
    }

    static ObjectNode error(ObjectNode row, JsonNode attrs) {
        String time = row.path("timeUnixNano").asText();
        double start = Long.parseLong(time) / 1e6;
        String source = row.path("otlp.name").asText();
        var run = JSON.createObjectNode().put("kind","application").put("failed",true)
                .put("id",time + "-" + source).put("trace",row.path("traceID").asText()).put("start",start).put("duration",0);
        var entry = run.putArray("entries").addObject().put("name",row.path("content").asText())
                .put("id",row.path("spanID").asText()).put("role","server").put("start",start).put("duration",0);
        var payload = entry.putObject("payload");
        payload.putObject("input").put("来源",source);
        payload.putObject("output").put("异常类型",attrs.path("exception.type").asText())
                .put("调用位置",source + "." + attrs.path("code.function").asText() + ":" + attrs.path("code.lineno").asText());
        return run;
    }

    static ObjectNode observation(ObjectNode row) throws IOException {
        String name = row.path("spanName").asText();
        boolean model = name.equals("claude_code.llm_request");
        boolean tool = name.equals("claude_code.tool");
        String kind = model || name.equals("llm.chat") ? "model" : tool ? "runtime" : name.split("[.]",2)[0];
        if (!Set.of("model","runtime","tool","application").contains(kind)) return null;
        var attrs = JSON.readTree(row.path("attributes").asText());
        String span = row.path("spanId").asText();
        String id = attrs.path(model ? "request_id" : "run.id").asText("");
        if (id.isEmpty() && !model && !tool) return null;
        double start = row.path("startTime").asDouble()/1e6;
        double duration = row.path("duration").asDouble()/1e6;
        boolean failed = row.path("statusCode").asInt()==2 || !attrs.path("success").asBoolean(true);
        var run = JSON.createObjectNode().put("kind",kind).put("trace",row.path("traceId").asText())
            .put("id",id.isEmpty() ? span : id).put("version",attrs.path("version.id").asText())
            .put("session",attrs.path("session.id").asText()).put("call",attrs.path(tool ? "tool_use_id" : "tool.id").asText())
            .put("tool",attrs.path(tool ? "tool_name" : "tool").asText()).put("failed",failed)
            .put("start",start).put("duration",duration);
        var entry = run.putArray("entries").addObject().put("id",span)
            .put("name",tool ? run.get("tool").asText() : kind.equals("model") ? name : name.substring(name.indexOf('.')+1))
            .put("role",attrs.path("agent").asText()).put("start",start).put("duration",duration)
            .put("model",attrs.path("model").asText());
        if (id.isEmpty()) entry.put("summaryOnly",true);
        if (failed) entry.put("error",attrs.path("error.type").asText("执行失败"));
        if (model) {
            if (attrs.has("first_content_ms")) entry.put("ttft",attrs.path("first_content_ms").asDouble());
            entry.put("input",attrs.path("input_tokens").asInt()).put("output",attrs.path("output_tokens").asInt())
                .put("cached",attrs.path("cache_read_tokens").asInt());
        } else if (kind.equals("model")) {
            entry.put("ttft",attrs.path("llm.ttft").asDouble()*1000);
            for (String k:List.of("input","output","cached")) entry.put(k,attrs.path("llm.tokens."+k).asInt());
        }
        return run;
    }

    public void close() {
        client.shutdown();
    }
}
