package cn.byfragments.resume.account;

import cn.byfragments.resume.common.Api;
import cn.byfragments.resume.common.ApiError;

import com.fasterxml.jackson.databind.JsonNode;

import jakarta.servlet.http.HttpServletResponse;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseCookie;
import org.springframework.web.bind.annotation.*;

import java.io.IOException;
import java.util.Locale;
import java.util.Map;

@RestController
@RequestMapping("/api")
record AccountController(AccountService accounts, Sessions sessions, @Value("${COOKIE_SECURE:false}") boolean secure) {
    private void cookie(HttpServletResponse response, String value, int age) {
        response.addHeader("Set-Cookie", ResponseCookie.from(AuthInterceptor.COOKIE, value)
                .path("/").maxAge(age).httpOnly(true).sameSite("Strict").secure(secure).build().toString());
    }

    private static String email(JsonNode input) {
        return input.path("email").asText("").strip().toLowerCase(Locale.ROOT);
    }

    @PostMapping("/auth/code")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void sendCode(@RequestBody JsonNode input, HttpServletResponse response) {
        String email = email(input);
        try {
            accounts.sendCode(email);
        } catch (IOException e) {
            System.getLogger("Accounts").log(System.Logger.Level.ERROR, "验证码邮件发送失败", e);
            response.setHeader("Retry-After", "60");
            throw new ApiError(502, "code_send_failed", "验证码邮件发送失败，请 60 秒后重试");
        }
    }

    @PostMapping("/auth/login")
    User login(@RequestBody JsonNode input, HttpServletResponse response) {
        User user = accounts.login(email(input), input.path("code").asText("").strip());
        if (user == null) throw new ApiError(401, "invalid_code", "验证码错误或已失效，请重新获取");
        cookie(response, sessions.issue(user.id()), Sessions.AGE);
        return user;
    }

    @PostMapping("/auth/logout")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void logout(HttpServletResponse response) {
        cookie(response, "", 0);
    }

    @GetMapping("/auth/me")
    User me(@RequestAttribute("user") User user) {
        return user;
    }

    private static int pageArg(String value, int max, int fallback) {
        try {
            int n = Integer.parseInt(value);
            return n > 0 && n <= max ? n : fallback;
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    @GetMapping("/admin/users")
    Map<String, ?> users(@RequestParam Map<String,String> params) {
        int size = pageArg(params.get("pageSize"),100,20);
        int page = pageArg(params.get("page"),100000,1);
        return accounts.search(params.getOrDefault("q", "").strip(), params.getOrDefault("status", ""), page, size);
    }

    @PatchMapping("/admin/users/{id}/status")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void setEnabled(@RequestAttribute("user") User user, @PathVariable String id, @RequestBody JsonNode input) {
        id = Api.id(id);
        var enabled = input.path("enabled");
        if (enabled.isMissingNode() || enabled.isNull()) throw new ApiError(400, "required", "请选择账号状态");
        if (!enabled.isBoolean()) throw new ApiError(400, "invalid_request", "请求内容格式错误");
        accounts.setEnabled(user, id, enabled.asBoolean());
    }
}
