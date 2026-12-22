package cn.byfragments.resume.render;

import cn.byfragments.resume.common.ApiError;
import com.microsoft.playwright.Browser;
import com.microsoft.playwright.BrowserType;
import com.microsoft.playwright.Playwright;
import com.microsoft.playwright.PlaywrightException;

import net.coobird.thumbnailator.Thumbnails;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.apache.tika.Tika;
import org.apache.tika.io.TikaInputStream;
import org.jodconverter.core.office.OfficeException;
import org.jodconverter.local.LocalConverter;
import org.jodconverter.local.office.ExistingProcessAction;
import org.jodconverter.local.office.LocalOfficeManager;
import org.jsoup.Jsoup;
import org.jsoup.nodes.DataNode;
import org.jsoup.safety.Cleaner;
import org.jsoup.safety.Safelist;

import javax.imageio.ImageIO;
import javax.imageio.stream.FileImageInputStream;
import java.io.*;
import java.nio.file.*;
import java.util.*;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.springframework.util.FileSystemUtils.deleteRecursively;

public final class Renderer implements AutoCloseable {
    private static final Map<String, String> FORMATS = Map.of(
            ".pdf", "application/pdf", ".png", "image/png", ".jpg", "image/jpeg", ".jpeg", "image/jpeg",
            ".doc", "application/msword", ".xls", "application/vnd.ms-excel", ".ppt", "application/vnd.ms-powerpoint",
            ".docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            ".xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
            ".pptx", "application/vnd.openxmlformats-officedocument.presentationml.presentation");
    private static final Safelist ALLOWED = Safelist.relaxed()
            .addTags("main","section","article","header","footer","aside","figure","figcaption","small","style")
            .addAttributes(":all","id","class","style","data-block-id","lang","dir")
            .removeProtocols("a","href","http","ftp").addProtocols("a","href","tel","#")
            .removeProtocols("img","src","http","https").addProtocols("img","src","data");
    private final Path root;
    private final String chrome;
    private final Tika tika = new Tika();
    private LocalOfficeManager office;
    private Playwright playwright;
    private Browser browser;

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
        deleteRecursively(path(key));
    }

    public static String extension(String name) {
        int dot = name.lastIndexOf('.');
        return dot == -1 ? "" : name.substring(dot).toLowerCase(Locale.ROOT);
    }

    public static boolean isPhoto(String name) {
        return name != null && FORMATS.getOrDefault(extension(name), "").startsWith("image/");
    }

    private static ApiError invalid(String message) {
        return new ApiError(422, "invalid_file", message);
    }

    public Asset upload(String name, InputStream in) throws IOException {
        String base = Path.of(name.replace('\\','/')).getFileName().toString();
        String ext = extension(base);
        if (!FORMATS.containsKey(ext)) throw invalid("不支持的文件类型");
        return render(base, ext, in);
    }

    public Asset draft(String html, String css) throws IOException {
        var markup = staticHtml(html, css).getBytes(UTF_8);
        return render("", ".html", new ByteArrayInputStream(markup));
    }

    private Asset render(String name, String ext, InputStream source) throws IOException {
        String key = UUID.randomUUID().toString();
        Path dir = Files.createDirectory(path(key));
        try {
            Path file = dir.resolve("resume" + ext);
            Files.copy(source, file);
            if (ext.equals(".html")) printHtml(file);
            else {
                try (var content = TikaInputStream.get(file)) {
                    if (!FORMATS.get(ext).equals(tika.detect(content))) throw invalid("文件格式不匹配");
                }
                if (isPhoto(name)) return new Asset(key, name, List.of(photo(file)));
                if (!ext.equals(".pdf")) convertOffice(file);
            }
            return new Asset(key, name, rasterize(dir));
        } catch (Exception e) {
            deleteRecursively(dir);
            throw e;
        }
    }

    private static Page photo(Path file) throws IOException {
        int side;
        try (var input = new FileImageInputStream(file.toFile())) {
            var readers = ImageIO.getImageReaders(input);
            if (!readers.hasNext()) throw invalid("无效图片");
            var reader = readers.next();
            try {
                reader.setInput(input);
                int w = reader.getWidth(0), h = reader.getHeight(0);
                if ((long) w * h > 50_000_000) throw invalid("图片过大");
                side = Math.min(3000, Math.max(w, h));
            } finally {
                reader.dispose();
            }
        }
        var image = Thumbnails.of(file.toFile()).size(side, side).useExifOrientation(true).asBufferedImage();
        ImageIO.write(image, "png", file.resolveSibling("page-1.png").toFile());
        return new Page(1, image.getWidth(), image.getHeight());
    }

    public static void rotatePhoto(Path file, int angle) throws IOException {
        if (angle != 90 && angle != 180 && angle != 270) throw new IOException("无效的页面角度 " + angle);
        Path tmp = file.resolveSibling(file.getFileName() + ".tmp.png");
        Thumbnails.of(file.toFile()).scale(1).rotate(-angle).toFile(tmp.toFile());
        Files.move(tmp, file, StandardCopyOption.ATOMIC_MOVE);
    }

    private synchronized void convertOffice(Path file) throws IOException {
        try {
            if (office == null) {
                var manager = LocalOfficeManager.builder().officeHome(System.getenv("OFFICE_HOME"))
                        .existingProcessAction(ExistingProcessAction.FAIL).build();
                manager.start();
                office = manager;
            }
            LocalConverter.make(office).convert(file.toFile()).to(file.resolveSibling("resume.pdf").toFile()).execute();
        } catch (OfficeException e) {
            throw new IOException("Office 转换失败", e);
        }
    }

    private static List<Page> rasterize(Path dir) throws IOException {
        org.apache.pdfbox.pdmodel.PDDocument document;
        try {
            document = Loader.loadPDF(dir.resolve("resume.pdf").toFile());
        } catch (IOException e) {
            throw invalid("文件必须是有效、未加密的 PDF");
        }
        try (var pdf = document) {
            int count = pdf.getNumberOfPages();
            if (pdf.isEncrypted() || count < 1 || count > 20) throw invalid("需要 1 至 20 页未加密的 PDF");
            var renderer = new PDFRenderer(pdf);
            List<Page> pages = new ArrayList<>();
            for (int i = 0; i < count; i++) {
                var box = pdf.getPage(i).getCropBox();
                float scale = 1500f / Math.max(box.getWidth(), box.getHeight());
                var image = renderer.renderImage(i, scale);
                ImageIO.write(image, "png", dir.resolve("page-" + (i + 1) + ".png").toFile());
                pages.add(new Page(i + 1, image.getWidth(), image.getHeight()));
            }
            return pages;
        }
    }

    static String staticHtml(String html, String css) {
        if (html.isBlank() || css.toLowerCase(Locale.ROOT).contains("</style")) throw invalid("无效的 HTML 或 CSS");
        var doc = Jsoup.parse(html);
        doc.select("script,iframe,object,svg,math,form,video,audio").remove();
        doc.body().prependChildren(doc.head().select("style"));
        var clean = new Cleaner(ALLOWED).clean(doc);
        clean.outputSettings().prettyPrint(false);
        clean.head().appendElement("meta").attr("charset","utf-8");
        clean.head().appendElement("meta").attr("http-equiv","Content-Security-Policy")
                .attr("content","default-src 'none'; style-src 'unsafe-inline'; img-src data:; base-uri 'none'; form-action 'none'");
        clean.head().appendElement("style").appendChild(new DataNode("@page{size:A4;margin:0.42in 0.45in}html{-webkit-print-color-adjust:exact}"));
        clean.head().appendChildren(clean.body().select("style"));
        clean.head().appendElement("style").appendChild(new DataNode(css));
        return clean.outerHtml();
    }

    private synchronized void printHtml(Path file) throws IOException {
        try {
            if (playwright == null) playwright = Playwright.create(new Playwright.CreateOptions()
                    .setEnv(Map.of("PLAYWRIGHT_SKIP_BROWSER_DOWNLOAD", "1")));
            if (browser == null || !browser.isConnected()) {
                browser = playwright.chromium().launch(new BrowserType.LaunchOptions()
                        .setExecutablePath(Path.of(chrome))
                        .setChromiumSandbox(!Boolean.parseBoolean(System.getenv("CHROME_NO_SANDBOX"))));
            }
            try (var context = browser.newContext(new Browser.NewContextOptions().setJavaScriptEnabled(false).setOffline(true))) {
                var page = context.newPage();
                page.navigate(file.toUri().toString());
                page.pdf(new com.microsoft.playwright.Page.PdfOptions().setFormat("A4").setPreferCSSPageSize(true)
                        .setPrintBackground(true).setPath(file.resolveSibling("resume.pdf")));
            }
        } catch (PlaywrightException e) {
            throw new IOException("Chromium 渲染失败", e);
        }
    }

    @Override public void close() throws OfficeException {
        try {
            if (playwright != null) playwright.close();
        } finally {
            if (office != null) office.stop();
        }
    }
}
