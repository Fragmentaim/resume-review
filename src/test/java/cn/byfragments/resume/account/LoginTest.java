package cn.byfragments.resume.account;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import cn.byfragments.resume.SpringIT;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

class LoginTest extends SpringIT {
    static final class RecordingMailSender implements MailSender {
        private final Map<String, String> sent = new HashMap<>();

        @Override public void send(String recipient, String code) {
            if (recipient.equals("fail@example.test")) throw new MailDeliveryException(new java.io.IOException());
            sent.put(recipient, code);
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class TestMail {
        @Bean @Primary RecordingMailSender recorder() { return new RecordingMailSender(); }
    }

    @Autowired RecordingMailSender recorder;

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
        String wrong = code.equals("000000") ? "111111" : "000000";
        mvc.perform(login.content(body.formatted(wrong))).andExpect(status().isUnauthorized());
        assertEquals(1, jdbc.queryForObject("SELECT attempts FROM email_login_codes WHERE email=?", Integer.class, email));
        var response = mvc.perform(login.content(body.formatted(code))).andExpect(status().isOk())
                .andExpect(jsonPath("$.email").value(email)).andReturn().getResponse();
        mvc.perform(login.content(body.formatted(code))).andExpect(status().isUnauthorized());
        var cookie = response.getCookie("resume_session");
        assertNotNull(cookie);
        assertTrue(cookie.isHttpOnly());
        assertEquals(604800, cookie.getMaxAge());
        mvc.perform(get("/api/auth/me").cookie(cookie)).andExpect(status().isOk());
        mvc.perform(get("/api/admin/users").cookie(cookie)).andExpect(status().isForbidden());
        jdbc.update("UPDATE users SET role='admin' WHERE email=?", email);
        mvc.perform(get("/api/admin/users").param("q",email).cookie(cookie))
                .andExpect(status().isOk()).andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].email").value(email));
        mvc.perform(patch("/api/admin/users/{id}/status", UUID.randomUUID()).cookie(cookie)
                .with(csrf().asHeader()).contentType("application/json").content("{\"enabled\":\"true\"}"))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/api/admin/users").param("page", "0").cookie(cookie)).andExpect(status().isBadRequest());
        jdbc.update("UPDATE users SET enabled=false WHERE email=?", email);
        mvc.perform(get("/api/auth/me").cookie(cookie)).andExpect(status().isUnauthorized());
        jdbc.update("UPDATE users SET enabled=true WHERE email=?", email);
        jdbc.update("UPDATE spring_session SET creation_time=creation_time-604801000");
        mvc.perform(get("/api/auth/me").cookie(cookie)).andExpect(status().isUnauthorized());
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM spring_session", Integer.class));
    }
}
