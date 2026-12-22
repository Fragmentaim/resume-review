package cn.byfragments.resume.revision;

import static cn.byfragments.resume.common.Api.JSON;
import static cn.byfragments.resume.common.ApiError.conflict;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardCopyOption.*;
import static java.nio.file.StandardOpenOption.*;
import static org.springframework.util.FileSystemUtils.deleteRecursively;

import cn.byfragments.resume.common.ApiError;
import cn.byfragments.resume.document.dto.SavedVersion;
import cn.byfragments.resume.document.entity.Version;
import cn.byfragments.resume.document.service.DocumentService;
import cn.byfragments.resume.render.Renderer;
import cn.byfragments.resume.revision.Draft.Source;

import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import java.io.*;
import java.nio.file.*;
import java.util.*;

@Slf4j
@RequiredArgsConstructor
public final class Drafts {
    private final Version version;
    private final Renderer renderer;
    private final DocumentService store;
    private final Path bridge;
    private String reviewed;

    private Path manifest(String name) {
        return renderer.path(version.storageKey()).resolve("draft").resolve(name);
    }

    private Draft read(String name) throws IOException {
        try (var input = Files.newInputStream(manifest(name))) {
            return JSON.readValue(input, Draft.class);
        } catch (NoSuchFileException e) {
            return null;
        }
    }

    private Draft current() throws IOException {
        var draft = read("current");
        // 保存成功后可能残留草稿记录，正式版本的文件不能再当草稿删除。
        if (draft == null || store.published(draft.preview().id())) return null;
        return draft.accepted();
    }

    private Draft original() throws IOException {
        String html = "ai".equals(version.source())
                ? Files.readString(renderer.path(version.storageKey()).resolve("resume.html")) : "";
        return new Draft(html, "", version.id().toString(), null, false);
    }

    private Draft visible(Draft candidate) throws IOException {
        if (candidate != null) return candidate;
        var accepted = current();
        return accepted != null ? accepted : original();
    }

    private void persist(Draft draft) throws IOException {
        var writing = manifest("writing");
        Files.createDirectories(writing.getParent());
        Files.write(writing, JSON.writeValueAsBytes(draft));
        Files.move(writing, manifest("candidate"), ATOMIC_MOVE, REPLACE_EXISTING);
    }

    public synchronized void prepare() throws IOException {
        Files.createDirectories(bridge);
        var original = bridge.resolve("original");
        if (Files.notExists(original, NOFOLLOW_LINKS)) {
            var tmp = Files.createTempDirectory(bridge, "source-");
            try (var files = Files.newDirectoryStream(renderer.path(version.storageKey()))) {
                for (var file : files) {
                    String name = file.getFileName().toString();
                    if (name.equals("resume.pdf") || name.matches("page-[0-9]+[.]png"))
                        Files.copy(file, tmp.resolve(name));
                }
                Files.move(tmp, original, ATOMIC_MOVE);
            } finally {
                deleteRecursively(tmp);
            }
        }
        if (Files.notExists(bridge.resolve("draft"), NOFOLLOW_LINKS)) reset(visible(read("candidate")).source());
    }

    private Path working() throws IOException {
        var dir = bridge.resolve("draft");
        if (!Files.isDirectory(dir, NOFOLLOW_LINKS)) throw new IOException("无法访问工作目录");
        return dir;
    }

    private void reset(Source src) throws IOException {
        Files.createDirectories(bridge.resolve("draft"));
        var dir = working();
        Files.writeString(dir.resolve("resume.html"), src.html(), NOFOLLOW_LINKS, CREATE, TRUNCATE_EXISTING);
        Files.writeString(dir.resolve("resume.css"), src.css(), NOFOLLOW_LINKS, CREATE, TRUNCATE_EXISTING);
    }

    private Source source() throws IOException {
        var dir = working();
        return new Source(readText(dir.resolve("resume.html")), readText(dir.resolve("resume.css")));
    }

    private static String readText(Path path) throws IOException {
        try (var in = Files.newInputStream(path, NOFOLLOW_LINKS)) {
            return new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        }
    }

    public synchronized void snapshot(ObjectNode state) throws IOException {
        var candidate = read("candidate");
        var draft = visible(candidate);
        state.put("revision", draft.revision())
                .put("submitted", draft.submitted())
                .put("pages", draft.preview() == null ? 0 : draft.preview().pages().size())
                .put("accepted", candidate == null && draft.preview() != null);
    }

    public synchronized InputStream preview(String revision, int page) throws IOException {
        var draft = visible(read("candidate"));
        if (!draft.revision().equals(revision) || draft.preview() == null
                || page < 1 || page > draft.preview().pages().size()) throw ApiError.notFound();
        return Files.newInputStream(pagePath(draft, page));
    }

    private Path pagePath(Draft draft, int page) {
        return renderer.path(draft.preview().id()).resolve("page-" + page + ".png");
    }

    public synchronized List<byte[]> render(String role) throws IOException, InterruptedException {
        var candidate = read("candidate");
        var draft = visible(candidate);
        var src = source();
        if (draft.needsRender(src, candidate != null)) draft = renderCandidate(src, candidate);

        var pages = new ArrayList<byte[]>();
        for (var page : draft.preview().pages()) pages.add(Files.readAllBytes(pagePath(draft, page.no())));
        if (role.equals("reviewer")) reviewed = draft.revision();
        return pages;
    }

    private Draft renderCandidate(Source src, Draft previous) throws IOException, InterruptedException {
        var asset = renderer.draft(src.html(), src.css());
        var draft = new Draft(src.html(), src.css(), asset.id(), asset, false);
        try {
            persist(draft);
        } catch (IOException e) {
            renderer.remove(asset.id());
            throw e;
        }
        if (previous != null) renderer.remove(previous.preview().id());
        return draft;
    }

    public synchronized ObjectNode submit() throws IOException {
        var candidate = read("candidate");
        if (candidate == null) throw conflict("请先审阅最新渲染结果");
        persist(candidate.submit(reviewed, source()));
        return JSON.createObjectNode().put("revision", candidate.revision()).put("status", "pending");
    }

    public synchronized void decide(String revision, boolean accept) throws IOException {
        var candidate = read("candidate");
        if (candidate == null || !candidate.awaitingDecision(revision))
            throw conflict("当前没有这份待确认的候选稿");

        var accepted = current();
        if (accept) {
            reset(candidate.source());
            Files.move(manifest("candidate"), manifest("current"), ATOMIC_MOVE, REPLACE_EXISTING);
            if (accepted != null) renderer.remove(accepted.preview().id());
        } else {
            reset(accepted != null ? accepted.source() : original().source());
            Files.delete(manifest("candidate"));
            renderer.remove(candidate.preview().id());
        }
    }

    public synchronized SavedVersion commit(String revision) throws IOException {
        var draft = current();
        if (draft == null || !draft.revision().equals(revision) || Files.exists(manifest("candidate")))
            throw conflict("请先采纳候选稿");

        var created = store.append(version, draft.preview(), "ai");
        try {
            if (source().equals(draft.source())) reset(original().source());
        } catch (IOException e) {
            log.error("版本已创建，工作目录清理失败 {}", revision, e);
        }
        try {
            Files.delete(manifest("current"));
        } catch (IOException e) {
            log.error("版本已创建，草稿清理失败 {}", revision, e);
        }
        return created;
    }

    public synchronized void release() throws IOException {
        var candidate = read("candidate");
        if (candidate != null) renderer.remove(candidate.preview().id());
        var accepted = current();
        if (accepted != null) renderer.remove(accepted.preview().id());
    }
}
