package cn.byfragments.resume;

import static cn.byfragments.resume.Api.*;
import static cn.byfragments.resume.Sql.*;

import io.javalin.Javalin;
import io.javalin.http.Context;

import jakarta.mail.MessagingException;

import java.io.UnsupportedEncodingException;
import java.security.SecureRandom;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Locale;
import java.util.Map;

import javax.sql.DataSource;

final class Accounts {
    private static final String COOKIE = "resume_session";
    private static final SecureRandom RANDOM = new SecureRandom();
    private final DataSource db;
    private final Sessions sessions = new Sessions(env("SESSION_SECRET", ""));
    private final LoginMail mail = new LoginMail(env("SMTP_ADDR", ""), env("SMTP_EMAIL", ""), env("SMTP_PASSWORD", ""));
    private final boolean secure = Boolean.parseBoolean(env("COOKIE_SECURE", "false"));

    Accounts(DataSource db) {
        this.db = db;
    }

    void routes(Javalin app) {
        app.beforeMatched("/api/*", this::authenticate);
        app.post("/api/auth/code", this::sendCode);
        app.post("/api/auth/login", this::login);
        app.post("/api/auth/logout", ctx -> {
            cookie(ctx, "", 0);
            ctx.status(204);
        });
        app.get("/api/auth/me", ctx -> ctx.json(user(ctx)));
        app.get("/api/admin/users", this::users);
        app.patch("/api/admin/users/{id}/status", this::setEnabled);
    }

    private void authenticate(Context ctx) throws SQLException {
        String route = ctx.endpointHandlerPath();
        switch (route) {
            case "/api/auth/code", "/api/auth/login", "/api/auth/logout" -> { return; }
        }
        String cookie = ctx.cookie(COOKIE);
        if (cookie == null) throw new ApiError(401, "unauthorized", "请先登录");
        String id = sessions.verify(cookie);
        try (var c = db.getConnection()) {
            User account = one(c, "SELECT * FROM users WHERE id=?::uuid AND enabled", Accounts::read, id);
            if (account == null) throw new ApiError(401, "unauthorized", "登录已失效");
            if (route.startsWith("/api/admin/") && !"admin".equals(account.role())) {
                throw new ApiError(403, "forbidden", "需要管理员权限");
            }
            ctx.attribute("user", account);
        }
    }

    private static User read(ResultSet row) throws SQLException {
        return new User(row.getString("id"), row.getString("email"), row.getString("role"),
                row.getBoolean("enabled"), row.getTimestamp("created_at").toInstant());
    }

    private void cookie(Context ctx, String value, int age) {
        ctx.header("Set-Cookie", COOKIE + "=" + value + "; Path=/; Max-Age=" + age
                + "; HttpOnly; SameSite=Strict" + (secure ? "; Secure" : ""));
    }

    private void sendCode(Context ctx) throws Exception {
        String email = body(ctx).path("email").asText("").strip().toLowerCase(Locale.ROOT);
        if (!LoginMail.valid(email)) throw new ApiError(400, "invalid_email", "请输入有效邮箱");
        String code = String.format(Locale.ROOT, "%06d", RANDOM.nextInt(1_000_000));
        try (var c = db.getConnection()) {
            int changed = execute(c, """
                INSERT INTO email_login_codes(email,digest,sent_at,expires_at,attempts)
                VALUES(?,?,now(),now()+interval '5 minutes',0)
                ON CONFLICT(email) DO UPDATE SET digest=excluded.digest,sent_at=excluded.sent_at,
                  expires_at=excluded.expires_at,attempts=0
                WHERE email_login_codes.sent_at <= now()-interval '1 minute'
                """, email, sessions.digest(email, code));
            if (changed == 0) throw new ApiError(429, "code_rate_limited", "验证码发送太频繁，请稍后再试");
        }
        try {
            mail.send(email, code);
        } catch (MessagingException | UnsupportedEncodingException e) {
            System.getLogger("Accounts").log(System.Logger.Level.ERROR, "验证码邮件发送失败", e);
            ctx.header("Retry-After", "60");
            throw new ApiError(502, "code_send_failed", "验证码邮件发送失败，请 60 秒后重试");
        }
        ctx.status(204);
    }

    private void login(Context ctx) throws Exception {
        var input = body(ctx);
        String email = input.path("email").asText("").strip().toLowerCase(Locale.ROOT);
        String code = input.path("code").asText("").strip();
        if (!LoginMail.valid(email) || !code.matches("[0-9]{6}")) throw invalidCode();
        User account = transaction(db, c -> {
            String digest = sessions.digest(email, code);
            Boolean ok = one(c, """
                UPDATE email_login_codes SET attempts=CASE WHEN digest=? THEN 5 ELSE attempts+1 END
                WHERE email=? AND attempts<5 AND expires_at>now() RETURNING digest=?
                """, rs -> rs.getBoolean(1), digest, email, digest);
            if (!Boolean.TRUE.equals(ok)) return null;
            execute(c, """
                INSERT INTO users(id,email,role,enabled,created_at)
                VALUES(gen_random_uuid(),?,'user',true,now()) ON CONFLICT(email) DO NOTHING
                """, email);
            return one(c, "SELECT * FROM users WHERE email=? AND enabled", Accounts::read, email);
        });
        if (account == null) throw invalidCode();
        cookie(ctx, sessions.issue(account.id()), Sessions.AGE);
        ctx.json(account);
    }

    private static ApiError invalidCode() {
        return new ApiError(401, "invalid_code", "验证码错误或已失效，请重新获取");
    }

    private static int pageArg(String value, int max, int fallback) {
        if (value == null) return fallback;
        try {
            int n = Integer.parseInt(value);
            return n > 0 && n <= max ? n : fallback;
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private void users(Context ctx) throws SQLException {
        int size = pageArg(ctx.queryParam("pageSize"), 100, 20);
        int page = pageArg(ctx.queryParam("page"), 100000, 1);
        String query = ctx.queryParam("q");
        String email = query == null ? "%" : "%" + query.strip() + "%";
        String filter = " FROM users WHERE email ILIKE ?" + switch (String.valueOf(ctx.queryParam("status"))) {
            case "enabled" -> " AND enabled";
            case "disabled" -> " AND NOT enabled";
            default -> "";
        };
        try (var c = db.getConnection()) {
            long total = one(c, "SELECT count(*)" + filter, rs -> rs.getLong(1), email);
            var items = list(c, "SELECT *" + filter + " ORDER BY created_at DESC,id DESC LIMIT ? OFFSET ?",
                    Accounts::read, email, size, (page - 1) * size);
            ctx.json(Map.of("items", items, "total", total));
        }
    }

    private void setEnabled(Context ctx) throws Exception {
        String id = id(ctx.pathParam("id"));
        var enabled = body(ctx).path("enabled");
        if (enabled.isMissingNode() || enabled.isNull()) throw new ApiError(400, "required", "请选择账号状态");
        if (!enabled.isBoolean()) throw new ApiError(400, "invalid_request", "请求内容格式错误");
        if (!enabled.asBoolean() && id.equals(user(ctx).id())) throw new ApiError(409, "admin_status", "无法停用当前管理员");
        try (var c = db.getConnection()) {
            if (execute(c, "UPDATE users SET enabled=? WHERE id=?::uuid", enabled.asBoolean(), id) == 0) throw ApiError.notFound();
        }
        ctx.status(204);
    }
}
