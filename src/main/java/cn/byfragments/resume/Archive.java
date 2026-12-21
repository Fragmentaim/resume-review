package cn.byfragments.resume;

import static cn.byfragments.resume.Api.*;

import static java.nio.charset.StandardCharsets.UTF_8;

import com.aliyun.openservices.log.Client;
import com.aliyun.openservices.log.common.LogItem;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import io.javalin.http.Context;
import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.api.trace.SpanId;

import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;

final class Archive implements AutoCloseable {
    private final String project = required("SLS_PROJECT");
    private final String store = required("SLS_LOGSTORE");
    private final String traces = required("SLS_TRACE_PROJECT");
    private final Client client;
    private final ThreadPoolExecutor writer = new ThreadPoolExecutor(1,2,30,TimeUnit.SECONDS,
        new ArrayBlockingQueue<>(80), (job,executor)->LoggerFactory.getLogger(Archive.class).error("SLS 写入队列已满"));

    Archive() {
        if (env("OTEL_EXPORTER_OTLP_TRACES_ENDPOINT",env("OTEL_EXPORTER_OTLP_ENDPOINT","")).isBlank())
            throw new IllegalArgumentException("SLS 需要配置 OTLP 链路地址");
        client = new Client(required("SLS_ENDPOINT"),required("SLS_ACCESS_KEY_ID"),required("SLS_ACCESS_KEY_SECRET"));
    }

    private static String required(String key) {
        String value=System.getenv(key);
        if (value==null || value.isBlank()) throw new IllegalArgumentException("缺少 "+key);
        return value;
    }

    void record(String run, SpanContext span, Object payload) {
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
                    item.PushBack("trace_id",span.getTraceId());
                    item.PushBack("span_id",span.getSpanId());
                    item.PushBack("call_id",span.getSpanId());
                    item.PushBack("part",Integer.toString(items.size()));
                    item.PushBack("payload",new String(data,start,end-start,UTF_8));
                    items.add(item);
                    start=end;
                }
                for (var item:items) item.PushBack("parts",Integer.toString(items.size()));
                client.PutLogs(project,store,"",items,"");
            } catch(Exception e) {
                LoggerFactory.getLogger(Archive.class).error("SLS 写入失败 {} {}", run,e.getClass().getSimpleName());
            }
        });
    }

    static void query(Context ctx, Archive archive, boolean detail) {
        if (archive==null) throw new ApiError(503,"not_configured","尚未配置 SLS 观测数据源");
        String run=detail ? id(ctx.pathParam("runId")) : "";
        String call=detail ? ctx.pathParam("callId") : "";
        if (detail && !SpanId.isValid(call)) throw new ApiError(400,"invalid_span","调用 ID 无效");
        try {
            ctx.json(detail ? archive.body(run,call) : archive.recent());
        } catch(Exception e) {
            LoggerFactory.getLogger(Archive.class).error("SLS 查询失败 {} {}",run,e.getClass().getSimpleName());
            throw new ApiError(502,"archive_unavailable","日志尚未就绪或查询失败，请稍后重试");
        }
    }

    private List<ObjectNode> rows(String db, String table, String query, int count) throws Exception {
        int now=(int)Instant.now().getEpochSecond();
        var result=client.GetLogs(db,table,now-604800,now+1,"",query,count,0,true);
        if (!result.IsCompleted()) throw new IOException("SLS 查询未完成");
        var rows=new ArrayList<ObjectNode>();
        for (var log:result.GetLogs()) {
            var row=JSON.createObjectNode();
            for (var c:log.GetLogItem().GetLogContents()) row.put(c.GetKey(),c.GetValue());
            rows.add(row);
        }
        return rows;
    }

    private JsonNode body(String run, String call) throws Exception {
        var chunks = new TreeMap<Integer,String>();
        int total=0;
        String query="msg:rrdetail and run_id:\""+run+"\" and call_id:\""+call+"\"";
        for (var row:rows(project,store,query,100)) {
            if (!run.equals(row.path("run_id").asText()) || !call.equals(row.path("call_id").asText())) continue;
            total=row.path("parts").asInt();
            chunks.put(row.path("part").asInt(),row.path("payload").asText());
        }
        if (total==0 || total!=chunks.size() || chunks.firstKey()!=0 || chunks.lastKey()!=total-1)
            throw new IOException("SLS 正文不完整");
        return JSON.readTree(String.join("",chunks.values()));
    }

    private List<ObjectNode> recent() throws Exception {
        var result=new ArrayList<ObjectNode>();
        for (var row:rows(traces,"logstore-tracing","serviceName:\"resume-review\"",1000)) {
            String name=row.path("spanName").asText();
            String kind=name.equals("llm.chat") ? "model" : name.split("\\.",2)[0];
            if (!Set.of("model","runtime","tool").contains(kind)) continue;
            var attrs=JSON.readTree(row.path("attributes").asText());
            if (!attrs.hasNonNull("run.id")) continue;
            double start=row.path("startTime").asDouble()/1e6;
            double duration=row.path("duration").asDouble()/1e6;
            boolean failed=row.path("statusCode").asInt()==2;
            var run=JSON.createObjectNode().put("kind",kind).put("trace",row.path("traceId").asText())
                .put("id",attrs.path("run.id").asText()).put("version",attrs.path("version.id").asText())
                .put("session",attrs.path("session.id").asText()).put("call",attrs.path("tool.id").asText())
                .put("tool",attrs.path("tool").asText()).put("failed",failed).put("start",start).put("duration",duration);
            var entry=run.putArray("entries").addObject().put("id",row.path("spanId").asText())
                .put("name",kind.equals("model") ? name : name.substring(name.indexOf('.')+1))
                .put("role",attrs.path("agent").asText()).put("start",start).put("duration",duration)
                .put("model",attrs.path("model").asText()).put("ttft",attrs.path("llm.ttft").asDouble()*1000);
            if (failed) entry.put("error",attrs.path("error.type").asText("执行失败"));
            for (String k:List.of("input","output","cached")) entry.put(k,attrs.path("llm.tokens."+k).asInt());
            result.add(run);
        }
        result.sort(Comparator.comparingDouble(r -> -r.path("start").asDouble()));
        return result;
    }

    public void close() throws InterruptedException {
        writer.shutdown();
        if (!writer.awaitTermination(5,TimeUnit.SECONDS)) writer.shutdownNow();
        client.shutdown();
    }
}
