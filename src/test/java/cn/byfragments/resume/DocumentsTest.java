package cn.byfragments.resume;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.util.List;
import java.util.UUID;

class DocumentsTest {
    @Test
    void usesFileStemAndPreservesWholeCharacters() {
        assertEquals("张三.实习", Documents.title(" ", "张三.实习.PDF"));
        assertEquals("自定义", Documents.title(" 自定义 ", "original.pdf"));
        assertEquals("未命名简历", Documents.title(null, ".pdf"));
        assertEquals("研".repeat(119) + "🧑", Documents.title(null, "研".repeat(119) + "🧑123.pdf"));
    }

    private Asset asset() {
        return new Asset(UUID.randomUUID().toString(), "实习.pdf", List.of(new Page(1, 600, 900)));
    }

    @Test
    @EnabledIfEnvironmentVariable(named="TEST_DATABASE_URL", matches=".+")
    void protectsOwnershipAndKeepsVersionTreeConsistent() throws Exception {
        try (var database = new TestDatabase(); var connection = database.db.getConnection()) {
            var db = database.db;
            String owner = UUID.randomUUID().toString();
            String other = UUID.randomUUID().toString();
            Sql.execute(connection, "INSERT INTO users VALUES (?::uuid,'one@example.test','user',true,now())", owner);
            var store = new ResumeStore(db);
            var doc = store.create(owner, "投递", asset());
            String id = doc.get("id").asText();
            String first = doc.get("currentVersionId").asText();
            assertEquals(404, assertThrows(ApiError.class, () -> ResumeStore.version(db, other, first)).status);
            assertThrows(ApiError.class, () -> store.delete(other, id, null));
            assertThrows(ApiError.class, () -> store.delete(owner, null, first));
            assertTrue(store.summaries(other).isEmpty());

            Version original = ResumeStore.version(db, owner, first);
            String second = ResumeStore.append(db, original, asset(), "upload").get("id").asText();
            var branch = ResumeStore.append(db, original, asset(), "ai");
            assertEquals(3, branch.get("versionNo").asInt());
            assertEquals(second, store.detail(owner, id).get("currentVersionId").asText());
            assertEquals(3, store.summaries(owner).get(0).get("versionCount").asInt());

            Version parent = store.parent(owner, id, null);
            String fourth = ResumeStore.append(db, parent, asset(), "upload").get("id").asText();
            store.select(parent);
            assertEquals(1, store.delete(owner, null, second).size());
            var result = store.detail(owner, id);
            assertEquals(first, result.get("currentVersionId").asText());
            assertEquals(fourth, result.at("/versions/0/id").asText());
            assertEquals(first, result.at("/versions/0/parentVersionId").asText());
            assertEquals(600, result.at("/versions/0/pages/0/width").asInt());
            assertThrows(ApiError.class, () -> ResumeStore.append(db, parent, asset(), "ai"));
            assertEquals(3, store.delete(owner, id, null).size());
            assertTrue(store.summaries(owner).isEmpty());
        }
    }
}
