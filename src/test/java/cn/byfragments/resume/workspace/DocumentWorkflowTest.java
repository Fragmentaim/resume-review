package cn.byfragments.resume.workspace;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import cn.byfragments.resume.SpringIT;
import cn.byfragments.resume.common.Api;
import cn.byfragments.resume.common.ApiError;
import cn.byfragments.resume.document.Version;
import cn.byfragments.resume.render.Asset;
import cn.byfragments.resume.render.Page;

import org.junit.jupiter.api.Test;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.ContentDisposition;
import org.springframework.http.MediaType;

import java.nio.file.Files;
import java.util.List;
import java.util.UUID;

class DocumentWorkflowTest extends SpringIT {
    @Test
    void usesFileStemAndPreservesWholeCharacters() {
        assertEquals("张三.实习", DocumentWorkflow.title(" ", "张三.实习.PDF"));
        assertEquals("自定义", DocumentWorkflow.title("自定义", "original.pdf"));
        assertEquals("未命名简历", DocumentWorkflow.title(null, ".pdf"));
        assertEquals("研".repeat(119) + "🧑", DocumentWorkflow.title(null, "研".repeat(119) + "🧑123.pdf"));
    }

    private Asset asset() {
        return new Asset(UUID.randomUUID().toString(), "实习.pdf", List.of(new Page(1, 600, 900)));
    }

    @Test
    void protectsOwnershipAndKeepsVersionTreeConsistent() {
        UUID owner = UUID.randomUUID();
        UUID other = UUID.randomUUID();
        jdbc.update("INSERT INTO users VALUES (?::uuid,'one@example.test','user',true,now())", owner);
        var originalAsset = asset();
        var doc = store.create(owner, "投递", originalAsset);
        String id = doc.id();
        String first = doc.currentVersionId();
        assertThrows(DuplicateKeyException.class, () -> store.create(owner,"重复",originalAsset));
        assertEquals(1,store.summaries(owner).size());
        assertEquals(404, assertThrows(ApiError.class, () -> store.version(other,first)).status);
        assertThrows(ApiError.class, () -> store.delete(other,id,null));
        assertThrows(ApiError.class, () -> store.delete(owner,null,first));
        assertTrue(store.summaries(other).isEmpty());

        Version original = store.version(owner,first);
        String second = store.append(original,asset(),"upload").version().id();
        var branch = store.append(original,asset(),"ai");
        assertEquals(3,branch.version().versionNo());
        assertEquals(second,store.detail(owner,id).document().currentVersionId());
        assertEquals(3,store.summaries(owner).get(0).versionCount());

        Version parent = store.parent(owner,UUID.fromString(id),null);
        String fourth = store.append(parent,asset(),"upload").version().id();
        store.select(owner, parent.id());
        assertEquals(1,store.delete(owner,null,second).size());
        var result = store.detail(owner,id);
        assertEquals(first,result.document().currentVersionId());
        assertEquals(fourth,result.versions().get(0).version().id());
        assertEquals(first,result.versions().get(0).version().parentVersionId());
        assertEquals(600,result.versions().get(0).pages().get(0).width());
        var json = Api.JSON.valueToTree(result);
        assertEquals(first,json.path("currentVersionId").asText());
        assertTrue(json.at("/versions/0/storageKey").isMissingNode());
        assertEquals(first,json.at("/versions/0/parentVersionId").asText());
        assertThrows(ApiError.class, () -> store.append(parent,asset(),"ai"));
        assertEquals(3,store.delete(owner,id,null).size());
        assertTrue(store.summaries(owner).isEmpty());
    }

    @Test
    void documentEndpoints() throws Exception {
        UUID owner = UUID.randomUUID();
        jdbc.update("INSERT INTO users VALUES (?::uuid,'files@example.test','user',true,now())", owner);
        var auth = cookie(owner.toString());
        var other = cookie(UUID.randomUUID().toString());
        var asset = asset();
        var doc = store.create(owner, "简历", asset);
        var version = store.version(owner, doc.currentVersionId());
        var dir = Files.createDirectories(renderer.path(version.storageKey()));
        Files.writeString(dir.resolve("resume.pdf"), "pdf");
        Files.writeString(dir.resolve("page-1.png"), "png");
        String url = "/api/versions/" + version.id();
        String file = url + "/file";

        mvc.perform(get(file).cookie(auth)).andExpect(status().isOk())
                .andExpect(content().contentType(MediaType.APPLICATION_PDF))
                .andExpect(content().string("pdf"));
        mvc.perform(get(file).param("pageNo", "1").cookie(auth))
                .andExpect(content().contentType(MediaType.IMAGE_PNG)).andExpect(content().string("png"));
        for (String page : List.of("-1", "0", "bad"))
            mvc.perform(get(file).param("pageNo", page).cookie(auth)).andExpect(status().isBadRequest());
        mvc.perform(get(file).param("download", "1").cookie(auth))
                .andExpect(header().string("Content-Disposition", org.hamcrest.Matchers.startsWith("attachment")));
        mvc.perform(get(file).param("pageNo", "2").cookie(auth)).andExpect(status().isNotFound());
        mvc.perform(get(file).param("format", "html").cookie(auth)).andExpect(status().isNotFound());
        mvc.perform(get(file).cookie(other)).andExpect(status().isNotFound());
        var original = mvc.perform(get(file).param("original", "1").cookie(auth)).andExpect(status().isOk())
                .andReturn().getResponse();
        var disposition = ContentDisposition.parse(original.getHeader("Content-Disposition"));
        assertTrue(disposition.isAttachment());
        assertEquals("实习.pdf", disposition.getFilename());

        var ai = store.append(version, asset(), "ai").version();
        Files.writeString(Files.createDirectories(renderer.path(ai.storageKey())).resolve("resume.html"), "<p>HTML</p>");
        mvc.perform(get("/api/versions/{id}/file", ai.id()).param("format", "html").cookie(auth))
                .andExpect(status().isOk()).andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_HTML))
                .andExpect(header().string("Content-Security-Policy", "sandbox; default-src 'none'"))
                .andExpect(content().string("<p>HTML</p>"));
        mvc.perform(get("/api/versions/{id}/file", ai.id()).param("original", "1").cookie(auth))
                .andExpect(status().isNotFound());

        mvc.perform(get("/api/documents/not-a-uuid").cookie(auth)).andExpect(status().isBadRequest());
        mvc.perform(multipart("/api/documents").cookie(auth).with(csrf())).andExpect(status().isBadRequest());
        mvc.perform(patch("/api/documents/{id}", doc.id()).cookie(auth).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content("{\"title\":\" 投递 \"}")).andExpect(status().isNoContent());
        assertEquals("投递", store.detail(owner, doc.id()).document().title());
        mvc.perform(patch(url).cookie(other).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"外人\"}")).andExpect(status().isNotFound());
        mvc.perform(patch(url).cookie(auth).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\" 初稿 \"}")).andExpect(status().isNoContent());
        mvc.perform(patch(url).cookie(auth).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{}")).andExpect(status().isBadRequest());
        assertEquals("初稿", store.version(owner, version.id()).name());
    }
}
