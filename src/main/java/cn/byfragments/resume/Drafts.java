package cn.byfragments.resume;

import static cn.byfragments.resume.Api.JSON;
import static cn.byfragments.resume.ApiError.conflict;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardCopyOption.*;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.*;
import java.nio.file.*;
import java.util.*;

final class Drafts {
    private static final Logger log = LoggerFactory.getLogger(Drafts.class);
    private final Version version;
    private final Renderer renderer;
    private final TeamData data;
    private final Path privateDir, bridge;
    private String reviewed;

    Drafts(Version version, Renderer renderer, TeamData data, Path bridge) {
        this.version = version;
        this.renderer = renderer;
        this.data = data;
        this.bridge = bridge;
        this.privateDir = renderer.path(version.storageKey()).resolve("draft");
    }

    private record Source(String html, String css) {}

    private record Draft(
            String html, String css, String revision, Asset preview, boolean submitted) {
        Source source() {
            return new Source(html, css);
        }
    }

    private Draft read(String name) throws Exception {
        Draft draft;
        try {
            draft = JSON.readValue(Files.readAllBytes(privateDir.resolve(name)), Draft.class);
        } catch (NoSuchFileException e) {
            return null;
        }
        // A successful commit may outlive the current manifest. Never discard its published asset.
        if (name.equals("current") && data.published(draft.preview.id())) return null;
        return draft;
    }

    private Draft original() throws IOException {
        var html =
                version.source().equals("ai")
                        ? Files.readString(
                                renderer.path(version.storageKey()).resolve("resume.html"))
                        : "";
        return new Draft(html, "", version.id(), null, false);
    }

    private Draft base() throws Exception {
        var accepted = read("current");
        return accepted == null
                ? original()
                : new Draft(
                        accepted.html, accepted.css, accepted.revision, accepted.preview, false);
    }

    private Draft load() throws Exception {
        var candidate = read("candidate");
        return candidate == null ? base() : candidate;
    }

    private void persist(Draft draft) throws IOException {
        Files.createDirectories(privateDir);
        var writing = privateDir.resolve("writing");
        Files.write(writing, JSON.writeValueAsBytes(draft));
        Files.move(writing, privateDir.resolve("candidate"), ATOMIC_MOVE, REPLACE_EXISTING);
    }

    synchronized void prepare() throws Exception {
        Files.createDirectories(bridge);
        var original = bridge.resolve("original");
        if (Files.notExists(original, NOFOLLOW_LINKS)) {
            var tmp = Files.createTempDirectory(bridge, "source-");
            try (var files = Files.list(renderer.path(version.storageKey()))) {
                for (var file : files.toList()) {
                    String name = file.getFileName().toString();
                    if (name.equals("resume.pdf") || name.matches("page-[0-9]+[.]png"))
                        Files.copy(file, tmp.resolve(name));
                }
                Files.move(tmp, original, ATOMIC_MOVE);
            } finally {
                if (Files.exists(tmp)) {
                    try (var files = Files.list(tmp)) {
                        for (var f : files.toList()) Files.delete(f);
                    }
                    Files.delete(tmp);
                }
            }
        }
        if (Files.notExists(bridge.resolve("draft"), NOFOLLOW_LINKS)) reset(load().source());
    }

    private Path working() throws IOException {
        Path path = bridge.resolve("draft");
        if (!Files.isDirectory(path, NOFOLLOW_LINKS)) throw new IOException("无法访问工作目录");
        return path;
    }

    private void reset(Source src) throws IOException {
        Files.createDirectories(bridge.resolve("draft"));
        var dir = working();
        Files.writeString(
                dir.resolve("resume.html"),
                src.html,
                NOFOLLOW_LINKS,
                StandardOpenOption.CREATE,
                StandardOpenOption.TRUNCATE_EXISTING);
        Files.writeString(
                dir.resolve("resume.css"),
                src.css,
                NOFOLLOW_LINKS,
                StandardOpenOption.CREATE,
                StandardOpenOption.TRUNCATE_EXISTING);
    }

    private Source source() throws IOException {
        var dir = working();
        return new Source(
                readText(dir.resolve("resume.html")), readText(dir.resolve("resume.css")));
    }

    static String readText(Path path) throws IOException {
        try (var in = Files.newInputStream(path, NOFOLLOW_LINKS)) {
            return new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        }
    }

    synchronized void snapshot(ObjectNode state) throws Exception {
        var candidate = read("candidate");
        var d = candidate != null ? candidate : base();
        state.put("revision", d.revision)
                .put("submitted", d.submitted)
                .put("pages", d.preview == null ? 0 : d.preview.pages().size())
                .put("accepted", candidate == null && d.preview != null);
    }

    synchronized InputStream preview(String revision, int page) throws Exception {
        var d = load();
        if (!d.revision.equals(revision)
                || d.preview == null
                || page < 1
                || page > d.preview.pages().size()) throw ApiError.notFound();
        return Files.newInputStream(renderer.path(d.preview.id()).resolve("page-" + page + ".png"));
    }

    synchronized ArrayNode render(String role) throws Exception {
        var pending = read("candidate");
        var d = pending == null ? base() : pending;
        var src = source();
        boolean changed = !src.equals(d.source());
        if (changed && d.submitted) throw conflict("用户尚未处理候选稿");
        if (src.html.isBlank() || !changed && pending == null) throw conflict("还没有候选稿");
        if (changed) {
            Asset asset = renderer.draft(src.html, src.css);
            d = new Draft(src.html, src.css, asset.id(), asset, false);
            try {
                persist(d);
            } catch (IOException e) {
                renderer.remove(asset.id());
                throw e;
            }
            if (pending != null) renderer.remove(pending.preview.id());
        }
        var pages = TeamMcp.images(renderer.path(d.preview.id()), 1, d.preview.pages().size());
        if (role.equals("reviewer")) reviewed = d.revision;
        return pages;
    }

    synchronized ObjectNode submit() throws Exception {
        var d = read("candidate");
        if (d == null || !d.revision.equals(reviewed)) throw conflict("请先审阅最新渲染结果");
        if (!source().equals(d.source())) throw conflict("候选稿已变化，请重新渲染并审阅");
        persist(new Draft(d.html, d.css, d.revision, d.preview, true));
        return JSON.createObjectNode().put("revision", d.revision).put("status", "pending");
    }

    synchronized void decide(String revision, boolean accept) throws Exception {
        var d = read("candidate");
        if (d == null || !d.submitted || !d.revision.equals(revision))
            throw conflict("当前没有这份待确认的候选稿");
        Draft old;
        if (accept) {
            old = read("current");
            reset(d.source());
            Files.move(
                    privateDir.resolve("candidate"),
                    privateDir.resolve("current"),
                    ATOMIC_MOVE,
                    REPLACE_EXISTING);
        } else {
            old = d;
            reset(base().source());
            Files.delete(privateDir.resolve("candidate"));
        }
        if (old != null) renderer.remove(old.preview.id());
    }

    synchronized ObjectNode commit(String revision) throws Exception {
        var d = read("current");
        if (d == null
                || !d.revision.equals(revision)
                || Files.exists(privateDir.resolve("candidate"))) throw conflict("请先采纳候选稿");
        var created = ResumeStore.append(data.db(), version, d.preview, "ai");
        try {
            if (source().equals(d.source())) reset(original().source());
        } catch (IOException e) {
            log.error("版本已创建，工作目录清理失败 {}", revision, e);
        }
        try {
            Files.delete(privateDir.resolve("current"));
        } catch (IOException e) {
            log.error("版本已创建，草稿清理失败 {}", revision, e);
        }
        return created;
    }

    synchronized void release() throws Exception {
        for (var name : List.of("current", "candidate")) {
            var d = read(name);
            if (d != null) renderer.remove(d.preview.id());
        }
        renderer.remove(version.storageKey());
    }
}
