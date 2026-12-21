package cn.byfragments.resume;

import static org.junit.jupiter.api.Assertions.*;

import com.sun.net.httpserver.HttpServer;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

class PageQueueTest {
    @Test
    @EnabledIfEnvironmentVariable(named="TEST_DATABASE_URL", matches=".+")
    @EnabledIfEnvironmentVariable(named="TEST_AMQP_URL", matches=".+")
    void retriesExistingJobAfterTemporaryFailure(@TempDir Path root) throws Exception {
        var submitted = new AtomicInteger();
        var polls = new AtomicInteger();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/jobs", exchange -> {
            try (exchange) {
                exchange.getRequestBody().readAllBytes();
                String response;
                if (exchange.getRequestMethod().equals("POST")) {
                    submitted.incrementAndGet();
                    response = "{\"data\":{\"jobId\":\"fixture\"}}";
                } else if (polls.incrementAndGet() == 1) {
                    exchange.sendResponseHeaders(503,-1);
                    return;
                } else {
                    response = "{\"data\":{\"state\":\"failed\"}}";
                }
                var json = response.getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200,json.length);
                exchange.getResponseBody().write(json);
            }
        });
        server.start();
        var provider = new Paddle("test","http://127.0.0.1:" + server.getAddress().getPort() + "/jobs");
        try (var fixture = new TestDatabase();
             var c = fixture.db.getConnection();
             var queue = new PageQueue(fixture.db,new Renderer(root,""),provider)) {
            UUID id = UUID.randomUUID();
            Sql.execute(c,"INSERT INTO users VALUES(?,'ocr@example.test','user',true,now())",id);
            Sql.execute(c,"INSERT INTO resume_documents(id,owner_id,title) VALUES(?,?,'fixture')",id,id);
            Sql.execute(c,"""
                INSERT INTO resume_versions(id,document_id,version_no,source,original_name,storage_key)
                VALUES(?,?,1,'upload','sample.pdf','asset')
                """,id,id);
            Sql.execute(c,"INSERT INTO resume_pages(version_id,page_no,width,height) VALUES(?,1,100,200)",id);
            Files.writeString(Files.createDirectory(root.resolve("asset")).resolve("page-1.png"),"synthetic");
            queue.start(System.getenv("TEST_AMQP_URL"),1);
            queue.queuePages(id.toString(),1);
            String status = "";
            for (int i = 0; i < 150 && !"failed".equals(status); i++) {
                Thread.sleep(100);
                status = Sql.one(c,"SELECT ocr_status FROM resume_pages",rs -> rs.getString(1));
            }
            assertEquals("failed", status);
            assertEquals(1,submitted.get());
            assertEquals(2,polls.get());
            assertEquals("fixture",Sql.one(c,"SELECT ocr_job_id FROM resume_pages",rs -> rs.getString(1)));
        } finally {
            server.stop(0);
        }
    }
}
