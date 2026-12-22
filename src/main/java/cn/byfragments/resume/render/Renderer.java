package cn.byfragments.resume.render;

import cn.byfragments.resume.common.ApiError;

import net.coobird.thumbnailator.Thumbnails;

import org.jsoup.Jsoup;
import org.jsoup.nodes.DataNode;
import org.jsoup.nodes.Element;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.zip.ZipException;
import java.util.zip.ZipFile;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.FileImageInputStream;

public final class Renderer {
    private static final String PDF_ERROR = "文件必须是有效、未加密的 PDF";
    private static final String FORMAT_ERROR = "请上传有效的 PDF、Word、Excel、PowerPoint、JPG 或 PNG 文件";
    private static final String OFFICE_ERROR = "Office 文件转换失败，请检查文件是否损坏或加密";
    private static final Map<String,String> OFFICE_ENTRIES = Map.of(
            ".docx", "word/document.xml", ".xlsx", "xl/workbook.xml", ".pptx", "ppt/presentation.xml");
    private static final Set<String> PHOTOS = Set.of(".jpg", ".jpeg", ".png");
    private static final byte[] OLE = {(byte)0xd0,(byte)0xcf,0x11,(byte)0xe0,(byte)0xa1,(byte)0xb1,0x1a,(byte)0xe1};
    private final Path root;
    private final String chrome;

    public Renderer(Path root, String chrome) throws IOException {
        this.root = Files.createDirectories(root.toAbsolutePath().normalize());
        this.chrome = chrome.isBlank() ? "chromium" : chrome;
    }

    public Path path(String key) {
        var file = root.resolve(key).normalize();
        if (!file.startsWith(root)) throw new IllegalArgumentException("文件路径无效");
        return file;
    }

    public void remove(String key) throws IOException {
        UUID.fromString(key);
        deleteDirectory(path(key));
    }

    private static void deleteDirectory(Path dir) throws IOException {
        if (Files.notExists(dir)) return;
        try (var files = Files.walk(dir)) {
            for (Path file : files.sorted(Comparator.reverseOrder()).toList()) Files.delete(file);
        }
    }

    public static String extension(String name) {
        int dot = name.lastIndexOf('.');
        return dot == -1 ? "" : name.substring(dot).toLowerCase(Locale.ROOT);
    }

    public static boolean isPhoto(String name) {
        return name != null && PHOTOS.contains(extension(name));
    }

    private static ApiError invalid(String message) {
        return new ApiError(422, "invalid_file", message);
    }

    public Asset upload(String name, InputStream in) throws IOException, InterruptedException {
        String base = Path.of(name.replace('\\','/')).getFileName().toString();
        String ext = extension(base);
        boolean isPhoto = PHOTOS.contains(ext);
        if (!(isPhoto || OFFICE_ENTRIES.containsKey(ext) || Set.of(".pdf",".doc",".ppt",".xls").contains(ext))) {
            throw invalid(FORMAT_ERROR);
        }
        Path dir = Files.createDirectory(path(UUID.randomUUID().toString()));
        try {
            Path original = dir.resolve("resume" + ext);
            Files.copy(in, original);
            if (isPhoto) {
                return new Asset(dir.getFileName().toString(), base, List.of(photo(original, ext)));
            }
            if (!ext.equals(".pdf")) convertOffice(original, ext);
            else try (var file = Files.newInputStream(original)) {
                if (!Arrays.equals(file.readNBytes(5), "%PDF-".getBytes(java.nio.charset.StandardCharsets.US_ASCII))) {
                    throw invalid(PDF_ERROR);
                }
            }
            return rasterize(dir, base);
        } catch (Exception e) {
            deleteDirectory(dir);
            throw e;
        }
    }

    private static Page photo(Path original, String ext) throws IOException {
        Path target = original.resolveSibling("page-1.png");
        int longest;
        try (var input = new FileImageInputStream(original.toFile())) {
            var readers = ImageIO.getImageReaders(input);
            if (!readers.hasNext()) throw invalid(FORMAT_ERROR);
            ImageReader reader = readers.next();
            try {
                reader.setInput(input);
                longest = Math.max(reader.getWidth(0), reader.getHeight(0));
                String expected = ext.equals(".png") ? "png" : "jpeg";
                if (!expected.equalsIgnoreCase(reader.getFormatName())
                        || (long)reader.getWidth(0) * reader.getHeight(0) > 50_000_000) throw invalid(FORMAT_ERROR);
            } finally {
                reader.dispose();
            }
        }
        try {
            int side = Math.min(longest, 3000);
            var image = Thumbnails.of(original.toFile()).size(side, side)
                    .useExifOrientation(true).asBufferedImage();
            ImageIO.write(image, "png", target.toFile());
            return new Page(1, image.getWidth(), image.getHeight());
        } catch (javax.imageio.IIOException e) {
            throw invalid(FORMAT_ERROR);
        }
    }

    public static void rotatePhoto(Path file, int angle) throws IOException {
        if (angle != 90 && angle != 180 && angle != 270) throw new IOException("无效的页面角度 " + angle);
        Path tmp = file.resolveSibling(file.getFileName() + ".tmp.png");
        Thumbnails.of(file.toFile()).scale(1).rotate(-angle).toFile(tmp.toFile());
        Files.move(tmp, file, StandardCopyOption.ATOMIC_MOVE);
    }

    private static void convertOffice(Path original, String ext) throws IOException, InterruptedException {
        if (OFFICE_ENTRIES.containsKey(ext)) {
            try (var zip = new ZipFile(original.toFile())) {
                if (zip.getEntry(OFFICE_ENTRIES.get(ext)) == null) throw invalid(FORMAT_ERROR);
            } catch (ZipException e) {
                throw invalid(FORMAT_ERROR);
            }
        } else try (var file = Files.newInputStream(original)) {
            if (!Arrays.equals(file.readNBytes(OLE.length), OLE)) throw invalid(FORMAT_ERROR);
        }
        Path dir = original.getParent(), profile = dir.resolve("profile");
        run(new ProcessBuilder("soffice", "-env:UserInstallation=" + profile.toUri(), "--headless",
                "--convert-to", "pdf", "--outdir", dir.toString(), original.toString()), OFFICE_ERROR);
        deleteDirectory(profile);
        if (!Files.isRegularFile(dir.resolve("resume.pdf"))) throw invalid(OFFICE_ERROR);
    }

    private static void run(ProcessBuilder command, String error) throws IOException, InterruptedException {
        if (command.redirectOutput() == ProcessBuilder.Redirect.PIPE) command.redirectOutput(ProcessBuilder.Redirect.DISCARD);
        Process process = command.redirectError(ProcessBuilder.Redirect.DISCARD).start();
        try {
            if (!process.waitFor(60, TimeUnit.SECONDS)) throw new IOException("渲染超时");
            if (process.exitValue() != 0) throw invalid(error);
        } finally {
            if (process.isAlive()) {
                process.descendants().forEach(ProcessHandle::destroyForcibly);
                process.destroyForcibly();
            }
        }
    }

    private static Asset rasterize(Path dir, String original) throws IOException, InterruptedException {
        String pdf = dir.resolve("resume.pdf").toString();
        Path info = dir.resolve("info");
        run(new ProcessBuilder("pdfinfo", "-enc", "UTF-8", pdf).redirectOutput(info.toFile()), PDF_ERROR);
        int count;
        try (var lines = Files.lines(info)) {
            count = lines.filter(line -> line.startsWith("Pages:")).mapToInt(line ->
                Integer.parseInt(line.substring(6).trim())).findFirst().orElse(0);
        }
        Files.delete(info);
        if (count < 1) throw invalid(PDF_ERROR);
        if (count > 20) throw invalid("PDF 最多支持 20 页");
        run(new ProcessBuilder("pdftoppm", "-png", "-scale-to", "1500", pdf, dir.resolve("page").toString()), PDF_ERROR);
        List<Page> pages = new ArrayList<>();
        for (int i = 1; i <= count; i++) {
            Path file = dir.resolve("page-" + i + ".png");
            if (count >= 10 && i < 10) Files.move(dir.resolve("page-0" + i + ".png"), file);
            try (var input = new FileImageInputStream(file.toFile())) {
                input.seek(16);
                pages.add(new Page(i, input.readInt(), input.readInt()));
            }
        }
        return new Asset(dir.getFileName().toString(), original, pages);
    }

    static String staticHtml(String markup, String css) {
        if (markup.isEmpty() || css.toLowerCase(Locale.ROOT).contains("</style")) {
            throw invalid("改稿需要有效的 HTML 和 CSS，渲染后不得超过 20 页");
        }
        var doc = Jsoup.parse(markup);
        doc.outputSettings().prettyPrint(false);
        doc.select("script,iframe,frame,frameset,object,embed,base,meta,link,svg,math,form,input,video,audio").remove();
        for (Element el : doc.getAllElements()) {
            for (var attr : el.attributes().asList()) {
                String name = attr.getKey(), value = attr.getValue().strip().toLowerCase(Locale.ROOT);
                if (name.startsWith("on") || Set.of("srcdoc","ping","srcset").contains(name)
                        || name.equals("src") && !value.startsWith("data:image/")
                        || name.equals("href") && !(el.normalName().equals("a") &&
                          (value.startsWith("https://") || value.startsWith("mailto:") || value.startsWith("tel:") || value.startsWith("#")))) {
                    el.removeAttr(name);
                }
            }
        }
        doc.head().prependElement("style").appendChild(new DataNode("@page{size:A4;margin:0.42in 0.45in}html{-webkit-print-color-adjust:exact}"));
        doc.head().prependElement("meta").attr("charset","utf-8");
        doc.head().prependElement("meta").attr("http-equiv","Content-Security-Policy")
                .attr("content","default-src 'none'; style-src 'unsafe-inline'; img-src data:; base-uri 'none'; form-action 'none'");
        doc.head().appendElement("style").appendChild(new DataNode(css));
        return doc.outerHtml();
    }

    public Asset draft(String html, String css) throws IOException, InterruptedException {
        String markup = staticHtml(html, css);
        Path dir = Files.createDirectory(path(UUID.randomUUID().toString()));
        try {
            Path file = Files.writeString(dir.resolve("resume.html"), markup);
            Path profile = dir.resolve("profile");
            var defaults = Files.createDirectories(profile.resolve("Default"));
            Files.writeString(defaults.resolve("Preferences"), """
                    {"profile":{"default_content_setting_values":{"javascript":2}}}
                    """);
            var command = new ProcessBuilder(chrome, "--headless", "--disable-dev-shm-usage",
                    "--disable-background-networking", "--disable-extensions",
                    "--user-data-dir=" + profile, "--no-pdf-header-footer", "--print-to-pdf=" + dir.resolve("resume.pdf"));
            if (Boolean.parseBoolean(System.getenv("CHROME_NO_SANDBOX"))) command.command().add("--no-sandbox");
            command.command().add(file.toUri().toString());
            run(command, "Chromium 渲染失败");
            deleteDirectory(profile);
            return rasterize(dir, "");
        } catch (Exception e) {
            deleteDirectory(dir);
            throw e;
        }
    }
}
