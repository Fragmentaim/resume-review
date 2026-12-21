package cn.byfragments.resume;

import static cn.byfragments.resume.Api.*;

import static java.nio.charset.StandardCharsets.UTF_8;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;

import io.javalin.Javalin;
import io.javalin.config.SizeUnit;
import io.javalin.http.staticfiles.Location;
import io.javalin.json.JavalinJackson;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;

public final class Application {
    public static void main(String[] args) throws Exception {
        Telemetry.setup();
        Path web = Path.of(env("WEB_DIR", "web/dist")).toAbsolutePath();
        var renderer = new Renderer(Path.of(env("DATA_DIR","data")), env("CHROME_PATH",""));
        try (var db = database(env("DATABASE_URL",""));
             var telemetry = new Telemetry();
             var queue = new PageQueue(db, renderer);
             var teams = new Teams(db, renderer, queue, telemetry)) {
            try (var sql = Application.class.getResourceAsStream("/schema.sql");
                 var con = db.getConnection(); var stmt = con.createStatement()) {
                stmt.execute(new String(sql.readAllBytes(), UTF_8));
            }
            var app = Javalin.create(config -> {
                config.showJavalinBanner = false;
                config.jsonMapper(new JavalinJackson(JSON, false));
                config.http.maxRequestSize = 11L << 20;
                config.jetty.multipartConfig.maxTotalRequestSize(11, SizeUnit.MB);
                config.staticFiles.add(web.toString(), Location.EXTERNAL);
                config.spaRoot.addHandler("/", ctx -> {
                    if (ctx.path().startsWith("/api/") || ctx.path().startsWith("/assets/"))
                        throw new ApiError(404, "not_found", "接口不存在");
                    ctx.header("Cache-Control", "no-cache").contentType("text/html; charset=utf-8")
                        .result(Files.newInputStream(web.resolve("index.html")));
                });
            });
            Api.configure(app);
            new Accounts(db).routes(app);
            new Documents(db, renderer, queue).routes(app, teams);
            queue.routes(app);
            teams.routes(app);
            telemetry.routes(app);
            queue.start();
            URI address = URI.create("http://" + env("HTTP_ADDR","127.0.0.1:8080"));
            var stopped = new CountDownLatch(1);
            app.events(e -> e.serverStopped(stopped::countDown));
            app.start(address.getHost(), address.getPort());
            Thread main = Thread.currentThread();
            Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                app.stop();
                try { main.join(30000); }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            }));
            stopped.await();
        }
    }

    static HikariDataSource database(String url) {
        var uri = URI.create(url);
        var cfg = new HikariConfig();
        cfg.setJdbcUrl("jdbc:postgresql://" + uri.getRawAuthority().replaceFirst("^.*@", "") +
            uri.getRawPath() + (uri.getRawQuery() == null ? "" : "?" + uri.getRawQuery()));
        if (uri.getUserInfo() != null) {
            var credentials = uri.getUserInfo().split(":",2);
            cfg.setUsername(credentials[0]);
            if (credentials.length == 2) cfg.setPassword(credentials[1]);
        }
        cfg.setMaximumPoolSize(20);
        cfg.setMinimumIdle(1);
        return new HikariDataSource(cfg);
    }
}
