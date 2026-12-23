package cn.byfragments.resume.team.service;

import cn.byfragments.resume.team.data.TeamData;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.ServletRequestAttributes;
import java.io.IOException;
import org.springframework.web.client.ResourceAccessException;
import cn.byfragments.resume.team.data.TeamMapper;
import cn.byfragments.resume.team.mcp.TeamProtocol;
import cn.byfragments.resume.team.sandbox.SandboxClient;
import cn.byfragments.resume.team.sandbox.SandboxHttpConfig;

import static cn.byfragments.resume.common.Api.JSON;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import static java.nio.charset.StandardCharsets.UTF_8;

import cn.byfragments.resume.SpringIT;
import cn.byfragments.resume.account.User;
import cn.byfragments.resume.common.ApiError;
import cn.byfragments.resume.document.entity.Version;
import cn.byfragments.resume.parsing.PageQueue;
import cn.byfragments.resume.observability.ModelProxy;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.doAnswer;
import cn.byfragments.resume.render.Asset;
import cn.byfragments.resume.render.Page;
import cn.byfragments.resume.render.Renderer;
import cn.byfragments.resume.revision.Drafts;

import io.modelcontextprotocol.spec.McpSchema.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import reactor.test.StepVerifier;

import java.net.URI;
import java.net.http.*;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@MockitoBean(types = PageQueue.class)
class TeamTest extends SpringIT {
    @MockitoSpyBean ModelProxy proxy;
    @Autowired TeamMapper mapper;
    @MockitoSpyBean SandboxClient sandbox;
    @Autowired SandboxHttpConfig internal;
    @LocalServerPort int publicPort;
    @TempDir Path tmp;
    @AutoClose Renderer draftRenderer;
    private final UUID owner = UUID.randomUUID();

    private Version version() throws Exception {
        jdbc.update(
                "INSERT INTO users VALUES (?::uuid,?,'user',true,now())",
                owner,
                owner + "@example.test");
        var asset =
                new Asset(UUID.randomUUID().toString(), "test.pdf", List.of(new Page(1, 600, 900)));
        var doc = store.create(owner, "测试", asset);
        var version = store.version(owner, doc.currentVersionId());
        jdbc.update(
                """
UPDATE resume_pages SET ocr_status='succeeded',
    ocr_blocks='[{"id":"P1-B01","text":"Go","label":"text","quad":[[0,0],[1,0],[1,1],[0,1]]}]'
WHERE version_id=?::uuid
""",
                version.id());
        Path dir = Files.createDirectories(tmp.resolve(asset.id()));
        Files.writeString(dir.resolve("resume.pdf"), "pdf");
        Files.writeString(dir.resolve("page-1.png"), "png");
        Files.writeString(dir.resolve("private"), "private");
        return version;
    }

    private TeamSession owned(UUID id) {
        var request = new ServletRequestAttributes(new MockHttpServletRequest());
        var team = teams.owned(new User(owner, "test@example.test", "user", true, null), id, request);
        request.requestCompleted();
        return team;
    }

    private TeamSession session(Version version, Renderer engine) {
        return new TeamSession(tmp, new TeamData(mapper, version.id().toString()),
                new Drafts(version, engine, store, tmp), engine.path(version.storageKey()), sandbox);
    }

    private AutoCloseable register(TeamSession team) {
        return sandbox.register(team)::run;
    }

    private String call(TeamSession team, String role, String name, String args) throws Exception {
        return rpc(team, role, "tools/call", """
                {"name":"%s","arguments":%s}
                """.formatted(name, args));
    }

    private HttpResponse<String> sendRpc(String token, String role, String body) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + internal.port() + "/mcp/" + role))
                .header("Content-Type", "application/json")
                .header("Authorization", "Bearer " + token)
                .POST(HttpRequest.BodyPublishers.ofString(body)).build();
        return HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());
    }

    private String rpc(TeamSession team, String role, String method, String params) throws Exception {
        var response = sendRpc(team.token, role, """
                {"jsonrpc":"2.0","id":1,"method":"%s","params":%s}
                """.formatted(method, params));
        assertEquals(200, response.statusCode(), response.body());
        return response.body();
    }

    @Test
    void readsOnlyRequestedPageAndKeepsOriginalCoordinates() throws Exception {
        var version = version();
        jdbc.update("""
                INSERT INTO resume_pages (version_id,page_no,width,height,ocr_status,ocr_job_id)
                VALUES (?::uuid,2,600,900,'queued','')
                """, version.id());
        var data = new TeamData(mapper, version.id().toString());
        assertEquals(2, data.pageCount());
        assertEquals(2, data.pages(null).size());
        var second = data.pages(2);
        assertEquals(1, second.size());
        assertEquals("queued", second.at("/0/status").asText());
        assertEquals(2, second.at("/0/page_no").asInt());
        assertEquals(1, data.locations().at("/P1-B01/quad/1/0").asInt());
        assertTrue(new TeamData(mapper, UUID.randomUUID().toString()).locations().isEmpty());
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "CHROME_PATH", matches = ".+")
    void committingAcceptedDraftQueuesNewVersionOnce() throws Exception {
        var v = version();
        var auth = cookie(owner.toString());
        var team = owned(v.id());
        String url = "/api/versions/" + v.id() + "/team/";
        Files.createDirectory(renderer.path(v.storageKey()));
        team.drafts.prepare();
        Files.writeString(team.dir.resolve("draft/resume.html"), "<p>简历</p>");
        team.drafts.render();
        String body = team.drafts.submit().toString();
        mvc.perform(post(url + "accept").cookie(auth).with(csrf()).contentType("application/json")
                .content(body)).andExpect(status().isNoContent());
        var result = mvc.perform(post(url + "commit").cookie(auth).with(csrf()).contentType("application/json")
                .content(body)).andExpect(status().isCreated()).andReturn();
        var saved = JSON.readTree(result.getResponse().getContentAsByteArray());
        assertEquals(v.id().toString(), saved.path("parentVersionId").asText());
        mvc.perform(post(url + "commit").cookie(auth).with(csrf()).contentType("application/json")
                .content(body)).andExpect(status().isConflict());
        verify(queue).queuePages(saved.path("id").asText(), 1);
        verifyNoMoreInteractions(queue);
    }

    @Test
    void routesTeamActionsAndRejectsMissingFields() throws Exception {
        var v = version();
        var auth = cookie(owner.toString());
        var url = "/api/versions/" + v.id() + "/team/";
        var team = owned(v.id());
        var mark = team.data.annotate("editor", List.of(new TeamData.Annotation(List.of("P1-B01"), "问题"))).get(0).asText();
        var body = JSON.createObjectNode().put("id", mark);
        mvc.perform(post(url + "stop").cookie(auth).with(csrf())).andExpect(status().isNoContent());
        mvc.perform(post(url + "ignore").cookie(auth).with(csrf()).contentType("application/json")
                .content(body.put("ignored", true).toString())).andExpect(status().isNoContent());
        body.remove("ignored");
        mvc.perform(post(url + "ignore").cookie(auth).with(csrf()).contentType("application/json")
                .content(body.toString())).andExpect(status().isBadRequest());
        assertTrue(team.snapshot().at("/annotations/0/ignored").asBoolean());
        for (var action : List.of("accept", "reject", "commit")) {
            mvc.perform(post(url + action).cookie(auth).with(csrf()).contentType("application/json")
                    .content("{}")).andExpect(status().isBadRequest());
            mvc.perform(post(url + action).cookie(auth).with(csrf()).contentType("application/json")
                    .content("{\"revision\":\"stale\"}")).andExpect(status().isConflict());
        }
        mvc.perform(post(url + "send").cookie(auth).with(csrf()).contentType("application/json")
                .content("{\"text\":\"hello\"}")).andExpect(status().isConflict());
        mvc.perform(post(url + "commit").cookie(cookie(UUID.randomUUID().toString())).with(csrf())
                .contentType("application/json").content("{}")).andExpect(status().isNotFound());
    }

    @Test
    void ssePublishesCurrentAndUpdatedState() throws Exception {
        var v = version();
        var request = get("/api/versions/{id}/team/events", v.id()).cookie(cookie(owner.toString()));
        var other = mvc.perform(request).andReturn();
        var result = mvc.perform(request)
                .andExpect(status().isOk()).andExpect(request().asyncStarted()).andReturn();
        header().string("X-Accel-Buffering", "no").match(result);
        await().until(() -> result.getResponse().getContentAsString(UTF_8).contains("annotations")
                && other.getResponse().getContentAsString(UTF_8).contains("annotations"));
        var team = owned(v.id());
        team.data.annotate("editor", List.of(new TeamData.Annotation(List.of("P1-B01"), "请说明项目背景")));
        team.changed(TeamSession.Part.ANNOTATIONS);
        await().until(() -> result.getResponse().getContentAsString(UTF_8).contains("请说明项目背景")
                && other.getResponse().getContentAsString(UTF_8).contains("请说明项目背景"));
        var states = result.getResponse().getContentAsString(UTF_8).lines()
                .filter(line -> line.startsWith("data:")).map(line -> line.substring(5)).toList();
        assertEquals(2, states.size());
        assertTrue(JSON.readTree(states.get(0)).path("annotations").isEmpty());
        assertEquals("请说明项目背景", JSON.readTree(states.get(1)).at("/annotations/0/problem").asText());
        assertEquals(1, JSON.readTree(states.get(1)).size());
        team.changed(TeamSession.Part.HISTORY);
        await().until(() -> result.getResponse().getContentAsString(UTF_8).lines().filter(l -> l.startsWith("data:")).count() >= 3);
        var history = JSON.readTree(result.getResponse().getContentAsString(UTF_8).lines()
                .filter(l -> l.startsWith("data:")).skip(2).findFirst().orElseThrow().substring(5));
        assertTrue(history.has("messages"));
        assertFalse(history.has("annotations"));
        assertFalse(history.has("locations"));
        result.getRequest().getAsyncContext().complete();
        other.getRequest().getAsyncContext().complete();
        var reopened = mvc.perform(request).andReturn();
        await().until(() -> reopened.getResponse().getContentAsString(UTF_8).contains("请说明项目背景"));
        assertTrue(reopened.getResponse().getContentAsString(UTF_8).contains("locations"));
        reopened.getRequest().getAsyncContext().complete();
    }

    @Test
    void routesOcrAndDraftChangesToTheRightVersion(@Autowired ApplicationEventPublisher publisher) throws Exception {
        var version = version();
        var session = owned(version.id());
        StepVerifier.create(session.watch())
                .expectNextMatches(e -> e.data().has("messages") && e.data().has("annotations"))
                .then(() -> publisher.publishEvent(new PageQueue.Changed(UUID.randomUUID().toString())))
                .then(() -> publisher.publishEvent(new PageQueue.Changed(version.id().toString())))
                .expectNextMatches(e -> e.data().size() == 1 && e.data().has("locations"))
                .then(() -> session.changed(TeamSession.Part.DRAFT))
                .expectNextMatches(e -> e.data().has("revision") && !e.data().has("locations"))
                .then(() -> session.changed(TeamSession.Part.JOBS))
                .expectNextMatches(e -> e.data().size() == 1 && e.data().has("jobs"))
                .thenCancel().verify(Duration.ofSeconds(5));
    }

    @Test
    void slowClientGetsFreshBaselineAfterBurst() throws Exception {
        var version = version();
        var session = owned(version.id());
        var ids = List.of("P1-B01");
        StepVerifier.create(session.watch(), 1)
                .expectNextMatches(e -> e.data().has("messages") && e.data().path("annotations").isEmpty())
                .then(() -> {
                    for (int i = 0; i < 100; i++) session.changed(TeamSession.Part.HISTORY);
                    session.data.annotate("editor", List.of(new TeamData.Annotation(ids, "仍然可见")));
                    session.changed(TeamSession.Part.ANNOTATIONS);
                    session.changed(TeamSession.Part.HISTORY);
                })
                .thenRequest(10)
                .thenConsumeWhile(e -> !e.data().at("/annotations/0/problem").asText().equals("仍然可见"))
                .expectNextMatches(e -> e.data().has("messages") && e.data().has("locations"))
                .thenCancel().verify(Duration.ofSeconds(5));
    }

    @Test
    void releaseEndsSubscriptionsAndDoesNotPrepareAnUnusedSandbox() throws Exception {
        var version = version();
        var team = owned(version.id());
        StepVerifier.create(team.watch()).expectNextCount(1)
                .then(() -> assertDoesNotThrow(() -> teams.release(version)))
                .expectComplete().verify(Duration.ofSeconds(5));
        assertThrows(ApiError.class, () -> team.send(new TeamSession.Message("advisor", "继续", null, null)));
        teams.release(version);
        assertFalse(Files.exists(team.dir));
    }

    @Test
    void callbackPortDoesNotServeUserRoutesAndPublicPortRejectsCallbacks() throws Exception {
        var team = session(version(), renderer);
        try (var registration = register(team)) {
            var client = HttpClient.newHttpClient();
            var callback = HttpRequest.newBuilder()
                    .header("Authorization", "Bearer " + team.token)
                    .POST(HttpRequest.BodyPublishers.noBody());
            var internalUri = "http://127.0.0.1:" + internal.port();
            var externalUri = "http://127.0.0.1:" + publicPort;
            var handler = HttpResponse.BodyHandlers.discarding();
            var valid = client.send(callback.uri(URI.create(internalUri + "/changed")).build(), handler);
            assertEquals(204, valid.statusCode());
            assertTrue(valid.headers().allValues("Set-Cookie").isEmpty());
            assertEquals(403, client.send(callback.uri(URI.create(externalUri + "/changed")).build(), handler).statusCode());
            assertEquals(401, client.send(callback.uri(URI.create(internalUri + "/api/auth/csrf")).GET().build(), handler).statusCode());
            assertEquals(404, sendRpc(team.token, "unknown", "{}").statusCode());
            assertEquals(202, sendRpc(team.token, "editor", "{\"method\":\"notifications/initialized\"}").statusCode());
            assertEquals(400, sendRpc(team.token, "editor", "x".repeat((2 << 20) + 1)).statusCode());
        }
    }

    @Test
    void modelCallbacksKeepTheRoleAndStreamBody() throws Exception {
        var team = session(version(), renderer);
        try (var registration = register(team)) {
            String stream = "data: 答复\n\ndata: [DONE]\n\n";
            doAnswer(call -> {
                HttpServletResponse res = call.getArgument(2);
                res.setContentType("text/event-stream");
                res.getOutputStream().write(stream.getBytes(UTF_8));
                res.flushBuffer();
                return null;
            }).when(proxy).forward(eq("/v1/messages"), eq("{}".getBytes(UTF_8)), any());
            var client = HttpClient.newHttpClient();
            String base = "http://127.0.0.1:" + internal.port();
            var callback = HttpRequest.newBuilder()
                    .header("Authorization", "Bearer " + team.token)
                    .header("Content-Type", "application/json");
            var model = callback.uri(URI.create(base + "/model/editor/v1/messages"))
                    .POST(HttpRequest.BodyPublishers.ofString("{}")).build();
            var response = client.send(model, HttpResponse.BodyHandlers.ofString());
            assertEquals(200, response.statusCode());
            assertEquals(stream, response.body());
            String batch = "{\"resourceLogs\":[]}";
            var logs = callback.uri(URI.create(base + "/v1/logs"))
                    .POST(HttpRequest.BodyPublishers.ofString(batch)).build();
            var accepted = client.send(logs, HttpResponse.BodyHandlers.ofString());
            assertEquals(200, accepted.statusCode());
            assertEquals("{}", accepted.body());
            verify(proxy).logs(JSON.readTree(batch));
            var runtime = callback.uri(URI.create(base + "/runtime/editor"))
                    .POST(HttpRequest.BodyPublishers.ofString("{\"hook_event_name\":\"PreToolUse\",\"pid\":12}")).build();
            assertEquals(204, client.send(runtime, HttpResponse.BodyHandlers.discarding()).statusCode());
        }
    }

    @Test
    void sharedRoleHandlerReadsOnlyTheConnectedVersion() throws Exception {
        var v = version();
        var first = session(v, renderer);
        var another = store.create(owner, "另一份", new Asset(UUID.randomUUID().toString(), "other.pdf",
                List.of(new Page(1, 600, 900))));
        var second = owned(another.currentVersionId());
        first.data.annotate("editor", List.of(new TeamData.Annotation(List.of("P1-B01"), "仅第一份可见")));
        Files.createDirectories(second.dir);
        try (var a = register(first); var b = register(second)) {
            assertEquals(401, sendRpc("wrong", "advisor", "{}").statusCode());
            assertTrue(call(first, "advisor", "list_annotations", "{}").contains("仅第一份可见"));
            assertTrue(call(second, "advisor", "list_annotations", "{}").contains("[]"));
        }
        assertEquals(401, sendRpc(first.token, "advisor", "{}").statusCode());
    }

    @Test
    void sdkNegotiatesProtocolAndListsOnlyAllowedTools() throws Exception {
        var session = session(version(), renderer);
        try (var listener = register(session)) {
            var init = rpc(session, "advisor", "initialize", """
                    {"protocolVersion":"2025-06-18","capabilities":{},"clientInfo":{"name":"test","version":"1"}}
                    """);
            assertTrue(init.contains("2025-06-18"), init);
            assertTrue(rpc(session, "advisor", "ping", "{}").contains("\"result\""));
            assertTrue(rpc(session, "advisor", "unknown", "{}").contains("-32601"));
            var permissions = Map.of("advisor", Set.<String>of(), "editor", Set.of("add_annotation", "show_job_match", "render_draft"),
                    "designer", Set.of("add_annotation", "render_draft"), "reviewer", Set.of("render_draft", "submit_draft"));
            for (var role : permissions.keySet()) {
                String response = rpc(session, role, "tools/list", "{}");
                var names = new HashSet<String>();
                for (var tool : JSON.readTree(response).at("/result/tools")) {
                    names.add(tool.path("name").asText());
                    assertFalse(tool.at("/inputSchema/properties").has("context"));
                }
                var expected = new HashSet<>(Set.of("view_resume", "get_ocr_blocks", "list_annotations"));
                expected.addAll(permissions.get(role));
                assertEquals(expected, names);
            }
            assertTrue(rpc(session, "editor", "tools/call", "{\"name\":\"list_annotations\"}").contains("[]"));
            assertTrue(call(session, "editor", "view_resume", "{\"page_no\":\"1\"}").contains("请按工具定义"));
            assertTrue(call(session, "editor", "show_job_match", """
                    {"job_title":"测试","requirements":[{"requirement":"Go","reason":"经历","matched":true,"extra":1}]}
                    """).contains("请按工具定义"));
        }
    }

    @Test
    void httpGatewayEnforcesRoleAndVersion() throws Exception {
        Version v = version();
        draftRenderer = new Renderer(tmp, "");
        var session = session(v, draftRenderer);
        for (var invalid :
                List.of(
                        "{\"role\":\"advisor\",\"option\":\"A\"}",
                        "{\"role\":\"editor\",\"reply\":\"q1\",\"text\":\" \"}",
                        "{\"role\":\"advisor\",\"reply\":\"q1\",\"option\":\"B\",\"text\":\"回答\"}")) {
            assertThrows(ApiError.class, () -> session.send(JSON.readValue(invalid, TeamSession.Message.class)));
        }
        session.drafts.prepare();
        assertFalse(Files.exists(tmp.resolve("original/private")));
        assertTrue(Files.exists(tmp.resolve("original/page-1.png")));
        try (var listener = register(session)) {
            String mark =
                    """
                    {"annotations":[{"block_ids":["P1-B01"],"problem":"请补充项目背景"}]}
                    """;
            assertTrue(call(session, "advisor", "view_resume", "{\"page_no\":1}").contains("image/png"));
            assertTrue(call(session, "advisor", "view_resume", "{\"page_no\":2}").contains("页码超出范围"));
            var blocks = call(session, "editor", "get_ocr_blocks", "{\"page_no\":1}");
            assertTrue(blocks.contains("P1-B01"));
            assertFalse(blocks.contains("quad"));
            assertTrue(call(session, "editor", "add_annotation", """
                    {"block_ids":["P1-B01"],"problem":"旧格式"}
                    """).contains("请按工具定义"));
            assertTrue(call(session, "advisor", "add_annotation", mark).contains("-32602"));
            assertTrue(call(session, "designer", "submit_draft", "{}").contains("-32602"));
            assertTrue(
                    call(session, "editor", "get_ocr_blocks", "{\"version_id\":\"foreign\"}")
                            .contains("请按工具定义"));
            assertTrue(call(session, "editor", "get_ocr_blocks", "{\"page_no\":2}").contains("页码超出范围"));
            assertTrue(
                    call(session, "editor", "add_annotation", mark.replace("B01", "B02"))
                            .contains("段落编号无效"));
            assertTrue(call(session, "editor", "add_annotation", mark.replace("[\"P1-B01\"]", "[\"P1-B01\",\"P1-B01\"]"))
                    .contains("段落编号无效或重复"));
            assertTrue(call(session, "editor", "add_annotation", mark).contains("annotation_ids"));
            assertTrue(
                    call(
                                    session,
                                    "editor",
                                    "show_job_match",
                                    """
{"job_title":"后端","requirements":[{"requirement":"Go","reason":"有相关经历","matched":true}]}
""")
                            .contains("job_match_id"));
            var state = session.snapshot();
            assertEquals(1, state.path("annotations").size());
            assertEquals(v.id().toString(), state.at("/annotations/0/versionId").asText());
            assertEquals(1, state.at("/locations/P1-B01/pageNo").asInt());
            assertEquals("后端", state.at("/jobs/0/jobTitle").asText());
            session.ignore(UUID.fromString(state.at("/annotations/0/id").asText()), true);
            assertTrue(session.snapshot().at("/annotations/0/ignored").asBoolean());
        }
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "CHROME_PATH", matches = ".+")
    void rejectingSecondDraftRestoresAcceptedFilesAfterRestart() throws Exception {
        var version = version();
        draftRenderer = new Renderer(tmp, System.getenv("CHROME_PATH"));
        var drafts = new Drafts(version, draftRenderer, store, tmp);
        drafts.prepare();
        var html = tmp.resolve("draft/resume.html");
        var css = tmp.resolve("draft/resume.css");
        Files.writeString(html, "<p>第一稿</p>");
        Files.writeString(css, "p{color:blue}");
        var firstPage = drafts.render().get(0);
        String first = drafts.submit().path("revision").asText();
        drafts.decide(first, true);

        Files.writeString(html, "<p>第二稿</p>");
        Files.writeString(css, "p{color:red}");
        drafts.render();
        String second = drafts.submit().path("revision").asText();
        var restored = new Drafts(version, draftRenderer, store, tmp);
        assertThrows(ApiError.class, () -> restored.decide(first, true));
        restored.decide(second, false);
        assertEquals("<p>第一稿</p>", Files.readString(html));
        assertEquals("p{color:blue}", Files.readString(css));
        assertFalse(Files.exists(draftRenderer.path(second)));
        try (var preview = restored.preview(first, 1)) {
            assertArrayEquals(firstPage, preview.readAllBytes());
        }
        var state = JSON.createObjectNode();
        restored.snapshot(state);
        assertTrue(state.path("accepted").asBoolean());
        assertFalse(state.path("submitted").asBoolean());
        restored.release();
        assertFalse(Files.exists(draftRenderer.path(first)));
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "CHROME_PATH", matches = ".+")
    void reviewerCanSubmitDesignerRenderAndReplacePendingDraft() throws Exception {
        var v = version();
        try (var engine = new Renderer(tmp, System.getenv("CHROME_PATH"))) {
            var session = session(v, engine);
            var drafts = session.drafts;
            drafts.prepare();
            var html = tmp.resolve("draft/resume.html");
            var state = JSON.createObjectNode();
            try (var listener = register(session)) {
                Files.writeString(html, "<p>第一稿</p>");
                assertTrue(call(session, "designer", "render_draft", "{}").contains("image/png"));
                assertTrue(call(session, "designer", "submit_draft", "{}").contains("-32602"));
                assertTrue(call(session, "reviewer", "submit_draft", "{}").contains("pending"));
                drafts.snapshot(state);
                String first = state.path("revision").asText();
                assertTrue(state.path("submitted").asBoolean());

                assertTrue(call(session, "editor", "render_draft", "{}").contains("image/png"));
                drafts.snapshot(state);
                assertEquals(first, state.path("revision").asText());
                assertTrue(state.path("submitted").asBoolean());

                Files.writeString(html, "<p>第二稿</p>");
                assertThrows(ApiError.class, drafts::submit);
                assertTrue(call(session, "editor", "render_draft", "{}").contains("image/png"));
                drafts.snapshot(state);
                String second = state.path("revision").asText();
                assertNotEquals(first, second);
                assertFalse(state.path("submitted").asBoolean());
                assertFalse(Files.exists(engine.path(first)));
                assertThrows(ApiError.class, () -> drafts.decide(second, true));
                assertTrue(call(session, "reviewer", "submit_draft", "{}").contains("pending"));
                assertThrows(ApiError.class, () -> drafts.decide(first, true));
                assertThrows(ApiError.class, () -> drafts.decide(first, false));
                drafts.decide(second, true);
                assertEquals("<p>第二稿</p>", Files.readString(html));
            }
        }
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "CHROME_PATH", matches = ".+")
    void onlyAcceptedSnapshotIsPublishedOnce() throws Exception {
        var v = version();
        draftRenderer = new Renderer(tmp, System.getenv("CHROME_PATH"));
        var drafts = new Drafts(v, draftRenderer, store, tmp);
        drafts.prepare();
        Path html = tmp.resolve("draft/resume.html");
        Files.writeString(html, "<p>Go</p>");
        drafts.prepare();
        assertEquals("<p>Go</p>", Files.readString(html));
        assertThrows(ApiError.class, drafts::submit);
        drafts.render();
        Files.writeString(html, "<p>Go 实习</p>");
        assertThrows(ApiError.class, drafts::submit);
        drafts.render();
        var revision = drafts.submit().path("revision").asText();
        assertThrows(ApiError.class, () -> drafts.commit(revision));
        Files.writeString(html, "<p>unreviewed</p>");
        drafts.decide(revision, true);
        assertEquals("<p>Go 实习</p>", Files.readString(html));
        var current = tmp.resolve(v.storageKey()).resolve("draft/current");
        byte[] snapshot = Files.readAllBytes(current);
        var result = drafts.commit(revision);
        assertEquals(v.id(), result.version().parentVersionId());
        assertEquals("", Files.readString(html));
        Files.write(current, snapshot);
        assertThrows(ApiError.class, () -> drafts.commit(revision));
        var state = JSON.createObjectNode();
        drafts.snapshot(state);
        assertEquals(v.id().toString(), state.path("revision").asText());
        Files.writeString(html, "<p>不采纳</p>");
        drafts.render();
        drafts.decide(drafts.submit().path("revision").asText(), false);
        assertEquals("", Files.readString(html));
        assertTrue(Files.exists(tmp.resolve(revision).resolve("resume.pdf")));
    }

    @Test
    void batchAnnotationsAreAtomicAndNotifyOnce(@Autowired TeamProtocol protocol) throws Exception {
        var version = version();
        var team = owned(version.id());
        var items = List.of(Map.of("block_ids", List.of("P1-B01"), "problem", "描述太短"),
                Map.of("block_ids", List.of("P1-B01"), "problem", "缺少成果"));
        var request = new JSONRPCRequest("2.0", "tools/call", 1, new CallToolRequest("add_annotation",
                Map.of("annotations", items)));
        var invalid = new JSONRPCRequest("2.0", "tools/call", 2, new CallToolRequest("add_annotation",
                Map.of("annotations", List.of(items.get(0), Map.of("block_ids", List.of("unknown"), "problem", "无效")))));
        assertEquals(-32602, protocol.respond(team, "advisor", request).error().code());
        assertTrue(((CallToolResult) protocol.respond(team, "editor", invalid).result()).isError());
        assertTrue(team.data.annotations().isEmpty());
        StepVerifier.create(team.watch())
                .expectNextMatches(event -> event.data().path("annotations").isEmpty())
                .then(() -> {
                    var result = (CallToolResult) protocol.respond(team, "designer", request).result();
                    var text = ((TextContent) result.content().get(0)).text();
                    var ids = assertDoesNotThrow(() -> JSON.readTree(text)).path("annotation_ids");
                    assertEquals(2, ids.size(), text);
                    assertNotEquals(ids.get(0), ids.get(1));
                })
                .expectNextMatches(event -> event.data().size() == 1 && event.data().path("annotations").size() == 2)
                .then(() -> assertDoesNotThrow(team::close))
                .expectComplete().verify(Duration.ofSeconds(5));
    }

    @Test void modelTransportFailuresReturnBadGateway() throws Exception {
        var team = session(version(), renderer);
        try (var registration = register(team)) {
            var req = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + internal.port() + "/model/editor/v1/messages"))
                    .header("Authorization", "Bearer " + team.token).header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString("{}")).build();
            org.mockito.Mockito.doThrow(new IOException("test"), new ResourceAccessException("test"))
                    .when(proxy).forward(anyString(), any(byte[].class), any());
            var client = HttpClient.newHttpClient();
            for (int i = 0; i < 2; i++) {
                var response = client.send(req, HttpResponse.BodyHandlers.ofString());
                assertEquals(502, response.statusCode());
                assertTrue(response.body().contains("model_unavailable"));
            }
        }
    }

    @Test void sweepKeepsRequestsSubscribersAndRunningAgentsUntilTheyFinish() throws Exception {
        var version = version();
        var user = new User(owner, "test@example.test", "user", true, null);
        var request = new ServletRequestAttributes(new MockHttpServletRequest());
        var team = teams.owned(user, version.id(), request);
        var root = team.dir.getParent();
        org.mockito.Mockito.doReturn("").when(sandbox).launch(eq(root), anyString());
        org.mockito.Mockito.doNothing().when(sandbox).command(eq(team), eq("send"), any());
        teams.reap();
        assertSame(team, owned(version.id()));
        request.requestCompleted();
        var stream = team.watch().subscribe();
        try {
            teams.reap();
            assertSame(team, owned(version.id()));
        } finally {
            stream.dispose();
        }

        Files.createDirectories(renderer.path(version.storageKey()));
        team.send(new TeamSession.Message("advisor","继续",null,null));
        var draft = team.dir.resolve("draft/resume.html");
        Files.writeString(draft,"草稿");
        Files.writeString(team.dir.resolve("history.json"),"{\"messages\":[\"已完成\"]}");
        org.mockito.Mockito.doReturn("resume-team-" + team.id()).when(sandbox).launch(root,"list");
        teams.reap();
        assertSame(team, owned(version.id()));
        assertEquals(202, sendRpc(team.token,"advisor","{\"method\":\"notifications/initialized\"}").statusCode());

        org.mockito.Mockito.doThrow(new IOException("list failed")).when(sandbox).launch(root, "list");
        assertThrows(IOException.class, teams::reap);
        assertSame(team, owned(version.id()));

        doAnswer(call -> {
            owned(version.id());
            return "";
        }).when(sandbox).launch(root,"list");
        teams.reap();
        assertSame(team, owned(version.id()));
        org.mockito.Mockito.doReturn("").when(sandbox).launch(root,"list");
        teams.reap();
        assertEquals(401, sendRpc(team.token,"advisor","{}").statusCode());
        var reopened = owned(version.id());
        assertNotSame(team, reopened);
        assertEquals("草稿",Files.readString(draft));
        assertEquals("已完成",reopened.snapshot().at("/messages/0").asText());
    }
}
