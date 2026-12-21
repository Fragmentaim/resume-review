package cn.byfragments.resume;

import com.rabbitmq.client.AMQP;
import com.rabbitmq.client.Channel;
import com.rabbitmq.client.Connection;
import com.rabbitmq.client.ConnectionFactory;
import com.rabbitmq.client.DefaultConsumer;
import com.rabbitmq.client.Delivery;
import com.rabbitmq.client.Envelope;

import io.javalin.Javalin;
import io.javalin.http.Context;
import io.opentelemetry.api.GlobalOpenTelemetry;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.metrics.DoubleHistogram;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.context.propagation.TextMapGetter;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;

import javax.sql.DataSource;

final class PageQueue implements AutoCloseable {
    private static final Logger LOG = LoggerFactory.getLogger(PageQueue.class);
    private static final String PAGES = "resume.pages";
    private static final String[] ROUTES = {PAGES, "resume.retry.5s", "resume.retry.30s"};
    private static final String PATH = "/api/versions/{id}/ocr";
    private static final TextMapGetter<Map<String,Object>> HEADERS = new TextMapGetter<>() {
        public Iterable<String> keys(Map<String,Object> headers) { return headers.keySet(); }
        public String get(Map<String,Object> headers, String key) {
            return headers == null || headers.get(key) == null ? null : headers.get(key).toString();
        }
    };
    private record Job(String versionId, int pageNo, int attempt) {}
    private record Task(String key, String originalName, String jobId, int width, int height) {}
    private record State(int pageNo, int width, int height, String ocrStatus) {}
    private record Listener(String id, ArrayBlockingQueue<Boolean> wake) {}

    private final DataSource db;
    private final Renderer renderer;
    private final Paddle paddle;
    private final List<Listener> listeners = new CopyOnWriteArrayList<>();
    private Connection connection;
    private Channel publisher;
    private CountDownLatch stopped;
    private final Map<Channel,String> subscriptions = new HashMap<>();
    private final DoubleHistogram duration = GlobalOpenTelemetry.getMeter("resume-review")
            .histogramBuilder("operation.duration").setUnit("s").build();


    PageQueue(DataSource db, Renderer renderer) {
        this(db, renderer, new Paddle(Api.env("PADDLEOCR_ACCESS_TOKEN", "")));
    }

    PageQueue(DataSource db, Renderer renderer, Paddle paddle) {
        this.db = db;
        this.renderer = renderer;
        this.paddle = paddle;
    }

    void routes(Javalin app) {
        app.get(PATH, ctx -> watch(ctx, ResumeStore.version(db, Api.user(ctx).id(), ctx.pathParam("id")).id()));
        app.post(PATH, ctx -> {
            String id = ResumeStore.version(db, Api.user(ctx).id(), ctx.pathParam("id")).id();
            List<Integer> pages;
            try (var c = db.getConnection()) {
                pages = Sql.list(c, """
                    UPDATE resume_pages SET ocr_status='queued',ocr_job_id=''
                    WHERE version_id=?::uuid AND ocr_status='failed' RETURNING page_no
                    """, rs -> rs.getInt(1), id);
            }
            enqueue(id, pages);
            ctx.status(204);
        });
    }

    private void watch(Context ctx, String id) throws SQLException, IOException, InterruptedException {
        var listener = new Listener(id, new ArrayBlockingQueue<>(1));
        listeners.add(listener);
        ctx.contentType("text/event-stream").header("Cache-Control", "no-cache, no-transform").header("X-Accel-Buffering","no");
        var out = ctx.res().getOutputStream();
        try {
            while (!Thread.currentThread().isInterrupted()) {
                List<State> states;
                try (var c = db.getConnection()) {
                    states = Sql.list(c, """
                        SELECT page_no,width,height,ocr_status FROM resume_pages
                        WHERE version_id=?::uuid ORDER BY page_no
                        """, rs -> new State(rs.getInt(1),rs.getInt(2),rs.getInt(3),rs.getString(4)), id);
                }
                out.write(("data: " + Api.JSON.writeValueAsString(states) + "\n\n").getBytes(StandardCharsets.UTF_8));
                out.flush();
                if (states.stream().noneMatch(s -> s.ocrStatus.equals("queued") || s.ocrStatus.equals("processing"))) return;
                while (listener.wake.poll(15, TimeUnit.SECONDS) == null) {
                    out.print(": keep-alive\n\n");
                    out.flush();
                }
            }
        } finally {
            listeners.remove(listener);
        }
    }

    private void notifyPages(String id) {
        for (var subscriber : listeners) {
            if (subscriber.id.equals(id)) subscriber.wake.offer(true);
        }
    }

    void start() throws Exception {
        start(Api.env("AMQP_URL",""), Integer.parseInt(Api.env("WORKERS","2")));
    }

    void start(String amqp, int workers) throws Exception {
        if (workers < 1 || workers > 8) throw new IllegalArgumentException("WORKERS 应为 1–8 之间的整数");
        var factory = new ConnectionFactory();
        factory.setUri(amqp);
        if (factory.getVirtualHost().isEmpty()) factory.setVirtualHost("/");
        connection = factory.newConnection();
        publisher = connection.createChannel();
        publisher.confirmSelect();
        publisher.queueDeclare("resume.dead", true, false, false, null);
        publisher.queueDeclare(PAGES, true, false, false,
                Map.of("x-dead-letter-exchange", "", "x-dead-letter-routing-key", "resume.dead"));
        for (int i = 1; i < ROUTES.length; i++) {
            publisher.queueDeclare(ROUTES[i], true, false, false, Map.of("x-message-ttl", i == 1 ? 5000 : 30000,
                    "x-dead-letter-exchange", "", "x-dead-letter-routing-key", PAGES));
        }
        try (var c = db.getConnection()) {
            Sql.execute(c, "UPDATE resume_pages SET ocr_status='queued' WHERE ocr_status='processing'");
        }
        stopped = new CountDownLatch(workers);
        for (int i = 0; i < workers; i++) {
            Channel channel = connection.createChannel();

            channel.basicQos(1);
            String consumer = channel.basicConsume(PAGES, false, new DefaultConsumer(channel) {
                @Override public void handleDelivery(String tag, Envelope envelope, AMQP.BasicProperties props, byte[] body)
                        throws IOException {
                    consume(channel, new Delivery(envelope, props, body));
                }
                @Override public void handleCancelOk(String tag) { stopped.countDown(); }
                @Override public void handleCancel(String tag) {
                    LOG.error("OCR 消费者意外取消 {}",tag);
                    stopped.countDown();
                }
            });
            subscriptions.put(channel, consumer);
        }
    }

    void queuePages(String id, int count) throws Exception {
        enqueue(id, IntStream.rangeClosed(1, count).boxed().toList());
    }

    private void enqueue(String id, List<Integer> pages) throws Exception {
        Exception failed = null;
        for (int page : pages) {
            Job job = new Job(id, page, 0);
            try {
                publish(job);
            } catch (Exception error) {
                update(job,"ocr_status='failed'"," AND ocr_status='queued'");
                if (failed == null) failed = error;
                else failed.addSuppressed(error);
            }
        }
        if (failed != null) {
            notifyPages(id);
            throw failed;
        }
    }

    private synchronized void publish(Job job) throws Exception {
        long start = System.nanoTime();
        boolean failed = false;
        String route = ROUTES[job.attempt];
        var span = GlobalOpenTelemetry.getTracer("resume-review").spanBuilder(route + " publish")
                .setSpanKind(SpanKind.PRODUCER).startSpan();
        try (var scope = span.makeCurrent()) {
            var headers = new HashMap<String,Object>();
            GlobalOpenTelemetry.getPropagators().getTextMapPropagator()
                    .inject(io.opentelemetry.context.Context.current(), headers, Map::put);
            var properties = new AMQP.BasicProperties.Builder().deliveryMode(2).headers(headers).build();
            publisher.basicPublish("", route, properties, Api.JSON.writeValueAsBytes(job));
            if (!publisher.waitForConfirms(5000)) throw new IOException("RabbitMQ 未确认投递");
        } catch (Exception error) {
            failed = true;
            span.setStatus(StatusCode.ERROR);
            throw error;
        } finally {
            duration.record((System.nanoTime()-start)/1e9, Attributes.builder()
                    .put("operation","queue.publish").put("queue",route).put("failed",failed).build());
            span.end();
        }
    }

    private void consume(Channel channel, Delivery delivery) throws IOException {
        long tag = delivery.getEnvelope().getDeliveryTag();
        try {
            Job job = Api.JSON.readValue(delivery.getBody(), Job.class);
            var parent = GlobalOpenTelemetry.getPropagators().getTextMapPropagator()
                    .extract(io.opentelemetry.context.Context.root(),delivery.getProperties().getHeaders(),HEADERS);
            try (var scope = parent.makeCurrent()) {
                handle(job);
            }
        } catch (Exception error) {
            LOG.error("OCR 任务处理失败 {}", error.getClass().getSimpleName());
            channel.basicNack(tag, false, false);
            return;
        }
        channel.basicAck(tag,false);
    }

    private void handle(Job job) throws Exception {
        Task task;
        try (var c = db.getConnection()) {
            task = Sql.one(c, """
                UPDATE resume_pages p SET ocr_status='processing' FROM resume_versions v
                WHERE p.version_id=v.id AND p.version_id=?::uuid AND p.page_no=? AND p.ocr_status='queued'
                RETURNING v.storage_key,v.original_name,p.ocr_job_id,p.width,p.height
                """, rs -> new Task(rs.getString(1),rs.getString(2),rs.getString(3),rs.getInt(4),rs.getInt(5)),
                job.versionId,job.pageNo);
        }
        if (task == null) return;
        long start = System.nanoTime();
        boolean failed = true;
        var span = GlobalOpenTelemetry.getTracer("resume-review").spanBuilder("ocr.page")
                .setSpanKind(SpanKind.CONSUMER).setAttribute("version.id",job.versionId)
                .setAttribute("page",job.pageNo).setAttribute("attempt",job.attempt+1).startSpan();
        try (var scope = span.makeCurrent()) {
            try {
                parse(job,task);
                failed = false;
            } catch (Paddle.Temporary temporary) {
                if (job.attempt + 1 >= ROUTES.length) throw temporary;
                update(job,"ocr_status='queued'","");
                publish(new Job(job.versionId,job.pageNo,job.attempt+1));
                return;
            }
        } catch (Exception error) {
            update(job,"ocr_status='failed'","");
            notifyPages(job.versionId);
            throw error;
        } finally {
            if (failed) span.setStatus(StatusCode.ERROR);
            duration.record((System.nanoTime()-start)/1e9, Attributes.builder()
                    .put("operation","ocr.page").put("failed",failed).build());
            span.end();
        }
        notifyPages(job.versionId);
    }

    private void parse(Job job, Task task) throws Exception {
        Instant deadline = Instant.now().plusSeconds(300);
        var path = renderer.path(task.key).resolve("page-" + job.pageNo + ".png");
        String remoteId = task.jobId;
        if (remoteId == null || remoteId.isEmpty()) {
            remoteId = paddle.submit(path, Renderer.isPhoto(task.originalName), deadline);
            update(job, "ocr_job_id=?", "", remoteId);
        }
        Paddle.Result result = paddle.await(remoteId, job.pageNo, deadline);
        if (result.angle() != 0) Renderer.rotatePhoto(path, result.angle());
        boolean swap = result.angle() == 90 || result.angle() == 270;
        update(job, "ocr_status='succeeded',ocr_blocks=?::jsonb,width=?,height=?", "",
                Api.JSON.writeValueAsString(result.blocks()), swap ? task.height : task.width, swap ? task.width : task.height);
    }

    private void update(Job job, String fields, String condition, Object... values) throws SQLException {
        var params = new ArrayList<>(List.of(values));
        params.add(job.versionId);
        params.add(job.pageNo);
        try (var c = db.getConnection()) {
            Sql.execute(c, "UPDATE resume_pages SET " + fields + " WHERE version_id=?::uuid AND page_no=?" + condition,
                    params.toArray());
        }
    }

    @Override public void close() throws IOException, InterruptedException {
        if (connection == null) return;
        try {
            for (var subscription : subscriptions.entrySet()) {
                var channel = subscription.getKey();
                if (channel.isOpen()) channel.basicCancel(subscription.getValue());
            }
            if (!subscriptions.isEmpty()) stopped.await(20, TimeUnit.SECONDS);
        } finally {
            connection.close();
        }
    }
}
