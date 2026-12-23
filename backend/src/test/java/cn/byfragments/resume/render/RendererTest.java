package cn.byfragments.resume.render;

import static org.junit.jupiter.api.Assertions.*;

import cn.byfragments.resume.common.ApiError;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import javax.imageio.ImageIO;

class RendererTest {
    @TempDir Path root;
    @org.junit.jupiter.api.AutoClose Renderer renderer;

    @Test void rejectsInvalidFormatsAndCleansStorage() throws Exception {
        renderer = new Renderer(root, "");
        assertThrows(IllegalArgumentException.class, () -> renderer.path("../other-user"));
        assertThrows(IllegalArgumentException.class, () -> renderer.remove("../other-user"));
        for (String ext : List.of("pdf","docx","doc","png","jpg","exe")) {
            assertThrows(ApiError.class, () -> renderer.upload("fake." + ext, new ByteArrayInputStream(new byte[]{1,2})));
        }
        try (var files = Files.list(root)) {
            assertEquals(0, files.count());
        }
    }

    @Test void rejectsUploadedHtmlAndCleansFailedDraft() throws Exception {
        renderer = new Renderer(root, root.resolve("missing-chrome").toString());
        var html = new ByteArrayInputStream("<p>test</p>".getBytes(StandardCharsets.UTF_8));
        assertThrows(ApiError.class, () -> renderer.upload("resume.html", html));
        assertThrows(IOException.class, () -> renderer.draft("<p>test</p>", ""));
        try (var files = Files.list(root)) {
            assertEquals(0, files.count());
        }
    }

    @Test void previewRotatesButOriginalDoesNot() throws Exception {
        renderer = new Renderer(root, "");
        var raw = new ByteArrayOutputStream();
        var image = new BufferedImage(90,60, BufferedImage.TYPE_INT_RGB);
        image.setRGB(0,0,0xffffff);
        ImageIO.write(image, "png", raw);
        var asset = renderer.upload("path\\photo.PNG", new ByteArrayInputStream(raw.toByteArray()));
        assertEquals("photo.PNG", asset.originalName());
        assertEquals(List.of(new Page(1,90,60)), asset.pages());
        var page = root.resolve(asset.id()).resolve("page-1.png");
        Renderer.rotatePhoto(page,90);
        var result = ImageIO.read(page.toFile());
        assertEquals(60, result.getWidth());
        assertEquals(0xffffff, result.getRGB(0,89) & 0xffffff);
        assertArrayEquals(raw.toByteArray(), Files.readAllBytes(page.resolveSibling("resume.png")));
    }

    @Test void sanitizesGeneratedMarkup() {
        var html = Renderer.staticHtml("""
            <style>p{color:red}</style><p data-block-id="P1-B03">经历</p>
            <script>alert(1)</script><img src="https://bad" srcset="bad" onerror="bad">
            <a href="javascript:bad" ping="bad">test</a><a href="https://example.org">ok</a>
            <svg><script>bad</script></svg><iframe srcdoc="bad"></iframe>
            """, "body{color:green}");
        assertTrue(html.contains("P1-B03"));
        assertTrue(html.contains("p{color:red}"));
        assertTrue(html.contains("default-src 'none'"));
        assertTrue(html.contains("https://example.org"));
        assertTrue(html.contains("body{color:green}"));
        assertFalse(html.contains("bad"));
        assertFalse(html.contains("<script"));
        assertThrows(ApiError.class, () -> Renderer.staticHtml("x","</STYLE><script>"));
    }

    @Test @EnabledIfEnvironmentVariable(named="GITHUB_ACTIONS", matches="true")
    void officeConversionPreservesUploadedDocument() throws Exception {
        Map<String,String> files = Map.of(
            "[Content_Types].xml", """
                <Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
                  <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
                  <Default Extension="xml" ContentType="application/xml"/>
                  <Override PartName="/word/document.xml"
                    ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/>
                </Types>
                """,
            "_rels/.rels", """
                <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                  <Relationship Id="rId1" Target="word/document.xml"
                    Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument"/>
                </Relationships>
                """,
            "word/document.xml", """
                <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
                  <w:body><w:p><w:r><w:t>简评示例</w:t></w:r></w:p></w:body>
                </w:document>
                """);
        var data = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(data)) {
            for (var entry : files.entrySet()) {
                zip.putNextEntry(new ZipEntry(entry.getKey()));
                zip.write(entry.getValue().getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
        }
        renderer = new Renderer(root,"");
        var asset = renderer.upload("示例.docx", new ByteArrayInputStream(data.toByteArray()));
        assertEquals(1,asset.pages().size());
        var dir = renderer.path(asset.id());
        assertArrayEquals(data.toByteArray(), Files.readAllBytes(dir.resolve("resume.docx")));
        assertTrue(Files.size(dir.resolve("resume.pdf")) > 0);
        assertFalse(Files.exists(dir.resolve("profile")));
    }

    @Test @EnabledIfEnvironmentVariable(named="CHROME_PATH", matches=".+")
    void draftRoundTrip() throws Exception {
        renderer = new Renderer(root, System.getenv("CHROME_PATH"));
        var draft = renderer.draft("<p>简历</p>", "p{font-size:20px}");
        assertEquals(1, draft.pages().size());
        var page = draft.pages().get(0);
        assertEquals(1500, page.height());
        assertEquals(1061, page.width(), 1);
        assertEquals("", draft.originalName());
        var folder = renderer.path(draft.id());
        assertFalse(Files.exists(folder.resolve("profile")));
        assertTrue(Files.readString(folder.resolve("resume.html")).contains("简历"));
        var image = ImageIO.read(folder.resolve("page-1.png").toFile());
        assertEquals(new Page(1, image.getWidth(), image.getHeight()), page);
        var pdf = folder.resolve("resume.pdf");
        try (var input = Files.newInputStream(pdf)) {
            var copy = renderer.upload("resume.pdf", input);
            assertEquals(draft.pages(), copy.pages());
            assertEquals(-1, Files.mismatch(folder.resolve("page-1.png"), renderer.path(copy.id()).resolve("page-1.png")));
        }
    }
}
