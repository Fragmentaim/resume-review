package cn.byfragments.resume.workspace;

import static org.junit.jupiter.api.Assertions.*;

import cn.byfragments.resume.SpringIT;
import cn.byfragments.resume.common.Api;
import cn.byfragments.resume.common.ApiError;
import cn.byfragments.resume.document.Version;
import cn.byfragments.resume.render.Asset;
import cn.byfragments.resume.render.Page;

import org.junit.jupiter.api.Test;
import org.springframework.dao.DuplicateKeyException;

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
        String owner = UUID.randomUUID().toString();
        String other = UUID.randomUUID().toString();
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

        Version parent = store.parent(owner,id,null);
        String fourth = store.append(parent,asset(),"upload").version().id();
        store.select(parent);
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
}
