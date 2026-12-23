package cn.byfragments.resume.account;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import cn.byfragments.resume.SpringIT;
import cn.byfragments.resume.common.Api;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.mail.MailSendException;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

class LoginTest extends SpringIT {
    static final class RecordingMailSender implements MailSender {
        private final Map<String, String> sent = new HashMap<>();

        @Override public void send(String recipient, String code) {
            if (recipient.equals("fail@example.test")) throw new MailSendException("测试投递失败");
            sent.put(recipient, code);
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class TestMail {
        @Bean @Primary RecordingMailSender recorder() { return new RecordingMailSender(); }
    }

    @Autowired RecordingMailSender recorder;

    @Test void onlyApiAndHealthAreServedByTomcat() throws Exception {
        for (var path : new String[]{"/", "/index.html", "/admin", "/documents/demo", "/actuator/env"})
            mvc.perform(get(path)).andExpect(status().isNotFound());
        mvc.perform(get("/actuator/health")).andExpect(jsonPath("$.status").exists());
        mvc.perform(get("/api/auth/me")).andExpect(status().isUnauthorized());
    }

    @Test
    void pagesFilteredUsersInStableOrder(@Autowired AccountService accounts) {
        jdbc.update("""
                INSERT INTO users (id, email, role, enabled, created_at)
                SELECT gen_random_uuid(), 'paging' || n || '@example.test', 'user', n <> 2,
                       timestamp '2025-01-01' + n * interval '1 day'
                FROM generate_series(1, 4) AS n
                """);
        var second = accounts.search("PAGING", "enabled", 2, 2);
        assertEquals(3, second.total());
        assertEquals(1, second.items().size());
        assertEquals("paging1@example.test", second.items().get(0).email());
        var beyond = accounts.search("paging", "", 3, 2);
        assertTrue(beyond.items().isEmpty());
        assertEquals(4, beyond.total());
        assertEquals(1, accounts.search("", "disabled", 1, 10).total());
    }

    @Test
    void rejectsMissingCsrfAndMapsMailFailure() throws Exception {
        var req = post("/api/auth/code").contentType("application/json")
                .content("{\"email\":\"fail@example.test\"}");
        mvc.perform(req).andExpect(status().isForbidden());
        mvc.perform(req.with(csrf().asHeader())).andExpect(status().isBadGateway())
                .andExpect(header().string("Retry-After", "60"))
                .andExpect(jsonPath("$.error.code").value("code_send_failed"));
    }

    @Test
    void validatesMailboxBeforeDelivery() throws Exception {
        var request = post("/api/auth/code").with(csrf().asHeader()).contentType("application/json");
        for (var address : java.util.List.of("", "demo", "Demo <demo@example.test>", "a@example.test,b@example.test",
                "demo@example.test\\r\\nBcc: guest@example.test")) {
            mvc.perform(request.content("{\"email\":\"" + address + "\"}"))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error.code").value("invalid_email"))
                    .andExpect(jsonPath("$.error.message").value("请输入有效邮箱"));
        }
        mvc.perform(request.content("{\"email\":\"  Demo+Tag@Example.Test  \"}")).andExpect(status().isNoContent());
        assertTrue(recorder.sent.containsKey("demo+tag@example.test"));
    }

    @Test
    void loginAttemptsAndPrivileges() throws Exception {
        String email = UUID.randomUUID() + "@example.test";
        var request = post("/api/auth/code").with(csrf().asHeader()).contentType("application/json")
                .content("{\"email\":\"" + email + "\"}");
        mvc.perform(request).andExpect(status().isNoContent());
        String code = recorder.sent.get(email);
        assertTrue(code.matches("[0-9]{6}"));
        mvc.perform(request).andExpect(status().isTooManyRequests());
        assertEquals(code, recorder.sent.get(email));

        var login = post("/api/auth/login").with(csrf().asHeader()).contentType("application/json");
        String body = "{\"email\":\"" + email + "\",\"code\":\"%s\"}";
        mvc.perform(login.content(body.formatted("abc123"))).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("invalid_code"))
                .andExpect(jsonPath("$.error.message").value("请输入六位数字验证码"));
        assertEquals(0, jdbc.queryForObject("SELECT attempts FROM email_login_codes WHERE email=?", Integer.class, email));
        String wrong = code.equals("000000") ? "111111" : "000000";
        mvc.perform(login.content(body.formatted(wrong))).andExpect(status().isUnauthorized());
        assertEquals(1, jdbc.queryForObject("SELECT attempts FROM email_login_codes WHERE email=?", Integer.class, email));
        var response = mvc.perform(login.content(body.formatted(" " + code + " "))).andExpect(status().isOk())
                .andExpect(jsonPath("$.email").value(email)).andReturn().getResponse();
        mvc.perform(login.content(body.formatted(code))).andExpect(status().isUnauthorized());
        var cookie = response.getCookie("resume_session");
        assertNotNull(cookie);
        assertTrue(cookie.isHttpOnly());
        assertEquals(604800, cookie.getMaxAge());
        mvc.perform(get("/api/auth/me").cookie(cookie)).andExpect(status().isOk());
        mvc.perform(get("/api/admin/profiles/cpu").cookie(cookie)).andExpect(status().isForbidden());
        mvc.perform(get("/api/admin/performance").cookie(cookie)).andExpect(status().isForbidden());
        mvc.perform(get("/api/admin/users").cookie(cookie)).andExpect(status().isForbidden());
        var actor = Api.JSON.readValue(response.getContentAsByteArray(), User.class);
        assertEquals(actor.id().toString(), jdbc.queryForObject(
                "SELECT principal_name FROM spring_session WHERE principal_name=?", String.class, actor.id().toString()));
        jdbc.update("UPDATE users SET role='admin' WHERE email=?", email);
        mvc.perform(get("/api/auth/me").cookie(cookie)).andExpect(status().isUnauthorized());
        cookie = signIn(email);
        mvc.perform(get("/api/admin/profiles/cpu?minutes=10081").cookie(cookie)).andExpect(status().isBadRequest());
        mvc.perform(get("/api/admin/profiles/unknown").cookie(cookie)).andExpect(status().isNotFound());
        mvc.perform(get("/api/admin/performance").cookie(cookie))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.error.code").value("not_configured"));
        mvc.perform(get("/api/admin/users").param("q",email).cookie(cookie))
                .andExpect(status().isOk()).andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].email").value(email));
        mvc.perform(patch("/api/admin/users/{id}/status", actor.id()).cookie(cookie)
                .with(csrf().asHeader()).contentType("application/json").content("{\"enabled\":false}"))
                .andExpect(status().isConflict());
        var update = patch("/api/admin/users/{id}/status", UUID.randomUUID()).cookie(cookie)
                .with(csrf().asHeader()).contentType("application/json");
        mvc.perform(update.content("{}")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("required"))
                .andExpect(jsonPath("$.error.message").value("请选择账号状态"));
        for (var value : java.util.List.of("\"true\"", "1", "0", "null", "[]", "{}")) {
            mvc.perform(update.content("{\"enabled\":" + value + "}")).andExpect(status().isBadRequest());
        }
        mvc.perform(update.content("{\"enabled\":false}")).andExpect(status().isNotFound());
        mvc.perform(get("/api/admin/users").param("pageSize", "101").cookie(cookie)).andExpect(status().isBadRequest());
        mvc.perform(get("/api/admin/users").param("page", "0").cookie(cookie)).andExpect(status().isBadRequest());
    }

    private jakarta.servlet.http.Cookie signIn(String email) throws Exception {
        jdbc.update("DELETE FROM email_login_codes WHERE email=?", email);
        mvc.perform(post("/api/auth/code").with(csrf().asHeader()).contentType("application/json")
                .content(Api.JSON.writeValueAsBytes(Map.of("email", email)))).andExpect(status().isNoContent());
        return mvc.perform(post("/api/auth/login").with(csrf().asHeader()).contentType("application/json")
                .content(Api.JSON.writeValueAsBytes(Map.of("email", email, "code", recorder.sent.get(email)))))
                .andExpect(status().isOk()).andReturn().getResponse().getCookie("resume_session");
    }

    @Test
    void disableRevokesEveryDeviceAndReactivationDoesNotRestoreThem() throws Exception {
        var adminId = UUID.randomUUID();
        jdbc.update("INSERT INTO users VALUES(?, 'admin@example.test', 'admin', true, now())", adminId);
        var admin = signIn("admin@example.test");
        var first = signIn("devices@example.test");
        var second = signIn("devices@example.test");
        var id = jdbc.queryForObject("SELECT id FROM users WHERE email='devices@example.test'", UUID.class);
        assertEquals(2, jdbc.queryForObject("SELECT count(*) FROM spring_session WHERE principal_name=?", Integer.class, id.toString()));
        for (boolean enabled : new boolean[]{false, true}) {
            mvc.perform(patch("/api/admin/users/{id}/status", id).cookie(admin)
                    .with(csrf().asHeader()).contentType("application/json")
                    .content(Api.JSON.writeValueAsBytes(Map.of("enabled", enabled)))).andExpect(status().isNoContent());
            mvc.perform(get("/api/auth/me").cookie(first)).andExpect(status().isUnauthorized());
            mvc.perform(get("/api/auth/me").cookie(second)).andExpect(status().isUnauthorized());
        }
        mvc.perform(get("/api/auth/me").cookie(signIn("devices@example.test"))).andExpect(status().isOk());
    }

    @Test
    void renewsSessionAndCookieOnlyWhileActive() throws Exception {
        var cookie = signIn("sliding@example.test");
        var id = jdbc.queryForObject("SELECT id::text FROM users WHERE email='sliding@example.test'", String.class);
        jdbc.update("""
                UPDATE spring_session SET creation_time=creation_time-864000000,
                    last_access_time=last_access_time-518400000, expiry_time=expiry_time-518400000
                WHERE principal_name=?
                """, id);
        var refreshed = mvc.perform(get("/api/auth/me").cookie(cookie)).andExpect(status().isOk())
                .andExpect(jsonPath("$.name").doesNotExist()).andReturn().getResponse().getCookie("resume_session");
        assertEquals(cookie.getValue(), refreshed.getValue());
        assertEquals(604800, refreshed.getMaxAge());
        assertTrue(refreshed.isHttpOnly());
        long remaining = jdbc.queryForObject("SELECT expiry_time FROM spring_session WHERE principal_name=?", Long.class, id)
                - System.currentTimeMillis();
        assertTrue(remaining > 604740000 && remaining <= 604800000);
        jdbc.update("UPDATE spring_session SET last_access_time=last_access_time-691200000, expiry_time=expiry_time-691200000 WHERE principal_name=?", id);
        mvc.perform(get("/api/auth/me").cookie(refreshed)).andExpect(status().isUnauthorized());
    }
}
