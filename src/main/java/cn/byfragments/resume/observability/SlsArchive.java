package cn.byfragments.resume.observability;

import static cn.byfragments.resume.common.Api.*;

import static java.nio.charset.StandardCharsets.UTF_8;

import com.aliyun.openservices.log.Client;
import com.aliyun.openservices.log.common.LogItem;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import io.opentelemetry.api.trace.SpanContext;

import lombok.extern.slf4j.Slf4j;

import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;

@Component
@ConditionalOnExpression("!'${SLS_ENDPOINT:}'.isEmpty()")
@Slf4j
final class SlsArchive implements AutoCloseable {
    private final String project, store, traces;
    private final Client client;
    private final ThreadPoolExecutor writer = new ThreadPoolExecutor(1,2,30,TimeUnit.SECONDS,
        new ArrayBlockingQueue<>(80), (job,executor)->log.error("SLS 写入队列已满"));

    SlsArchive(Environment env) {
        if (env.getProperty("OTEL_EXPORTER_OTLP_TRACES_ENDPOINT", env.getProperty("OTEL_EXPORTER_OTLP_ENDPOINT","")).isBlank())
            throw new IllegalArgumentException("SLS 需要配置 OTLP 链路地址");
        traces = env.getRequiredProperty("SLS_TRACE_PROJECT");
        project = env.getRequiredProperty("SLS_PROJECT");
        store = env.getRequiredProperty("SLS_LOGSTORE");
        client = new Client(env.getRequiredProperty("SLS_ENDPOINT"), env.getRequiredProperty("SLS_ACCESS_KEY_ID"),
                env.getRequiredProperty("SLS_ACCESS_KEY_SECRET"));
    }

    void record(String run, SpanContext span, Object payload) {
        write(run, span.getTraceId(), span.getSpanId(), payload);
    }

    void request(String id, byte[] body) throws IOException {
        write(id, "", "input", prompt(JSON.readTree(body)));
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
                        write(id(fields.get("request_id")), event.path("traceId").asText(), "output", fields.get("response"));
                }
    }

    private void write(String run, String trace, String call, Object payload) {
        writer.execute(()->{
            try {
                var items = new ArrayList<LogItem>();
                var data = JSON.writeValueAsBytes(payload);
                for (int start=0; start<data.length;) {
                    int end = Math.min(start+(192<<10),data.length);
                    while (end<data.length && (data[end]&0xc0)==0x80) end--;
                    var item = new LogItem((int) Instant.now().getEpochSecond());
                    item.PushBack("service","resume-review");
                    item.PushBack("msg","rrdetail");
                    item.PushBack("run_id",run);
                    item.PushBack("trace_id",trace);
                    item.PushBack("span_id",call);
                    item.PushBack("call_id",call);
                    item.PushBack("part",Integer.toString(items.size()));
                    item.PushBack("payload",new String(data,start,end-start,UTF_8));
                    items.add(item);
                    start=end;
                }
                for (var item:items) item.PushBack("parts",Integer.toString(items.size()));
                client.PutLogs(project,store,"",items,"");
            } catch(Exception e) {
                log.error("SLS 写入失败 {} {}", run,e.getClass().getSimpleName());
            }
        });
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
        var rows = rows(project, store, "msg:rrdetail and run_id:\"" + run + "\"", 100);
        return detail(run, call, rows);
    }

    static JsonNode detail(String run, String call, List<ObjectNode> rows) throws IOException {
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
        result.sort(Comparator.comparingDouble(r -> -r.path("start").asDouble()));
        return result;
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

    public void close() throws InterruptedException {
        writer.shutdown();
        if (!writer.awaitTermination(5,TimeUnit.SECONDS)) writer.shutdownNow();
        client.shutdown();
    }
}
