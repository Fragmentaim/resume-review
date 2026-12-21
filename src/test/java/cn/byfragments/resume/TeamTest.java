package cn.byfragments.resume;

import static cn.byfragments.resume.Api.JSON;

import static org.junit.jupiter.api.Assertions.*;

import static java.nio.charset.StandardCharsets.UTF_8;

import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;

import java.net.UnixDomainSocketAddress;
import java.nio.channels.*;
import java.nio.file.*;
import java.util.*;

import javax.sql.DataSource;

class TeamTest {
    @TempDir Path tmp;

    private Version version(DataSource db) throws Exception {
        String owner = UUID.randomUUID().toString();
        try (var c = db.getConnection()) {
            Sql.execute(
                    c,
                    "INSERT INTO users VALUES (?::uuid,'team@example.test','user',true,now())",
                    owner);
        }
        var asset =
                new Asset(UUID.randomUUID().toString(), "test.pdf", List.of(new Page(1, 600, 900)));
        var doc = new ResumeStore(db).create(owner, "测试", asset);
        var version = ResumeStore.version(db, owner, doc.path("currentVersionId").asText());
        try (var c = db.getConnection()) {
            Sql.execute(
                    c,
                    """
UPDATE resume_pages SET ocr_status='succeeded',ocr_blocks='[{"id":"P1-B01","text":"Go","label":"text","quad":[[0,0],[1,0],[1,1],[0,1]]}]'
WHERE version_id=?::uuid
""",
                    version.id());
        }
        Path dir = Files.createDirectories(tmp.resolve(asset.id()));
        Files.writeString(dir.resolve("resume.pdf"), "pdf");
        Files.writeString(dir.resolve("page-1.png"), "png");
        Files.writeString(dir.resolve("private"), "private");
        return version;
    }

    private String call(Path bridge, String role, String name, String args) throws Exception {
        try (var channel =
                SocketChannel.open(UnixDomainSocketAddress.of(bridge.resolve("team.sock")))) {
            byte[] body =
                    """
                    {"id":1,"method":"tools/call","params":{"name":"%s","arguments":%s}}
                    """
                            .formatted(name, args)
                            .getBytes(UTF_8);
            var output = Channels.newOutputStream(channel);
            output.write(
                    ("POST /mcp/"
                                    + role
                                    + " HTTP/1.1\r\n"
                                    + "Host: workspace\r\n"
                                    + "Connection: close\r\n"
                                    + "Content-Length: "
                                    + body.length
                                    + "\r\n\r\n")
                            .getBytes(UTF_8));
            output.write(body);
            String response = new String(Channels.newInputStream(channel).readAllBytes(), UTF_8);
            assertTrue(response.startsWith("HTTP/1.1 200"), response);
            return response;
        }
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "TEST_DATABASE_URL", matches = ".+")
    void unixGatewayEnforcesRoleAndVersion() throws Exception {
        try (var database = new TestDatabase();
                var telemetry = new Telemetry();
                var gateway = new TeamGateway(telemetry)) {
            Version v = version(database.db);
            var session =
                    new TeamSession(
                            v,
                            tmp,
                            new TeamData(database.db, UUID.fromString(v.id())),
                            gateway,
                            new Renderer(tmp, ""),
                            telemetry);
            for (var invalid :
                    List.of(
                            "{\"role\":\"advisor\",\"option\":\"A\"}",
                            "{\"role\":\"editor\",\"reply\":\"q1\",\"text\":\" \"}",
                            "{\"role\":\"advisor\",\"reply\":\"q1\",\"option\":\"B\",\"text\":\"回答\"}")) {
                assertThrows(ApiError.class, () -> session.send(JSON.readTree(invalid)));
            }
            session.drafts.prepare();
            assertFalse(Files.exists(tmp.resolve("original/private")));
            assertTrue(Files.exists(tmp.resolve("original/page-1.png")));
            try (var listener = gateway.listen(session)) {
                String mark =
                        """
                        {"block_ids":["P1-B01"],"problem":"请补充项目背景"}
                        """;
                assertTrue(call(tmp, "advisor", "add_annotation", mark).contains("-32602"));
                assertTrue(call(tmp, "designer", "submit_draft", "{}").contains("-32602"));
                assertTrue(
                        call(tmp, "editor", "get_ocr_blocks", "{\"version_id\":\"foreign\"}")
                                .contains("请按工具定义"));
                assertTrue(
                        call(tmp, "editor", "get_ocr_blocks", "{\"page_no\":2}")
                                .contains("页码超出范围"));
                assertTrue(
                        call(tmp, "editor", "add_annotation", mark.replace("B01", "B02"))
                                .contains("段落编号无效"));
                assertTrue(call(tmp, "editor", "add_annotation", mark).contains("annotation_id"));
                assertTrue(
                        call(
                                        tmp,
                                        "editor",
                                        "show_job_match",
                                        """
{"job_title":"后端","requirements":[{"requirement":"Go","reason":"有相关经历","matched":true}]}
""")
                                .contains("job_match_id"));
                var state = session.snapshot();
                assertEquals(1, state.path("annotations").size());
                assertEquals(v.id(), state.at("/annotations/0/versionId").asText());
                assertEquals(1, state.at("/locations/P1-B01/pageNo").asInt());
                assertEquals("后端", state.at("/jobs/0/jobTitle").asText());
                session.data.ignore(state.at("/annotations/0/id").asText(), true);
                assertTrue(session.snapshot().at("/annotations/0/ignored").asBoolean());
            }
        }
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "TEST_DATABASE_URL", matches = ".+")
    @EnabledIfEnvironmentVariable(named = "CHROME_PATH", matches = ".+")
    void onlyReviewedAndAcceptedSnapshotIsPublishedOnce() throws Exception {
        try (var database = new TestDatabase()) {
            var v = version(database.db);
            var drafts =
                    new Drafts(
                            v,
                            new Renderer(tmp, System.getenv("CHROME_PATH")),
                            new TeamData(database.db, UUID.fromString(v.id())),
                            tmp);
            drafts.prepare();
            Path html = tmp.resolve("draft/resume.html");
            Files.writeString(html, "<p>Go</p>");
            drafts.prepare();
            assertEquals("<p>Go</p>", Files.readString(html));
            drafts.render("designer");
            assertThrows(ApiError.class, drafts::submit);
            drafts.render("reviewer");
            Files.writeString(html, "<p>Go 实习</p>");
            assertThrows(ApiError.class, drafts::submit);
            drafts.render("reviewer");
            var revision = drafts.submit().path("revision").asText();
            assertThrows(ApiError.class, () -> drafts.commit(revision));
            Files.writeString(html, "<p>unreviewed</p>");
            drafts.decide(revision, true);
            assertEquals("<p>Go 实习</p>", Files.readString(html));
            var current = tmp.resolve(v.storageKey()).resolve("draft/current");
            byte[] snapshot = Files.readAllBytes(current);
            var result = drafts.commit(revision);
            assertEquals(v.id(), result.get("parentVersionId").asText());
            assertEquals("", Files.readString(html));
            Files.write(current, snapshot);
            assertThrows(ApiError.class, () -> drafts.commit(revision));
            var state = JSON.createObjectNode();
            drafts.snapshot(state);
            assertEquals(v.id(), state.path("revision").asText());
            Files.writeString(html, "<p>不采纳</p>");
            drafts.render("reviewer");
            drafts.decide(drafts.submit().path("revision").asText(), false);
            assertEquals("", Files.readString(html));
            assertTrue(Files.exists(tmp.resolve(revision).resolve("resume.pdf")));
        }
    }
}
