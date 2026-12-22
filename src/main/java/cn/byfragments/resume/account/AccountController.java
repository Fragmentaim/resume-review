package cn.byfragments.resume.account;

import cn.byfragments.resume.common.Api;
import cn.byfragments.resume.common.ApiError;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.*;

import java.util.Locale;
import java.util.Map;

@RestController
@RequestMapping("/api")
record AccountController(AccountService accounts) {
    record CodeRequest(String email) {}
    record LoginRequest(String email, String code) {}
    record StatusRequest(Object enabled) {}

    private static String email(String value) {
        return value == null ? "" : value.strip().toLowerCase(Locale.ROOT);
    }

    @GetMapping("/auth/csrf")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void csrf(CsrfToken token) {
        token.getToken();
    }

    @PostMapping("/auth/code")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void sendCode(@RequestBody CodeRequest input) {
        accounts.sendCode(email(input.email()));
    }

    @PostMapping("/auth/login")
    User login(@RequestBody LoginRequest input, HttpServletRequest request) {
        var user = accounts.login(email(input.email()), input.code() == null ? "" : input.code().strip());
        if (user == null) throw new ApiError(401, "invalid_code", "验证码错误或已失效，请重新获取");
        var previous = request.getSession(false);
        if (previous != null) previous.invalidate();
        request.getSession().setAttribute("userId", user.id());
        return user;
    }

    @GetMapping("/auth/me")
    User me(@AuthenticationPrincipal User user) {
        return user;
    }

    @GetMapping("/admin/users")
    Map<String, ?> users(@RequestParam(defaultValue = "") String q, @RequestParam(defaultValue = "") String status,
                         @RequestParam(defaultValue = "1") int page, @RequestParam(defaultValue = "20") int pageSize) {
        if (page < 1 || page > 100000 || pageSize < 1 || pageSize > 100)
            throw new ApiError(400, "invalid_request", "分页参数超出范围");
        return accounts.search(q.strip(), status, page, pageSize);
    }

    @PatchMapping("/admin/users/{id}/status")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void setEnabled(@AuthenticationPrincipal User user, @PathVariable String id, @RequestBody StatusRequest input) {
        if (input.enabled() == null) throw new ApiError(400, "required", "请选择账号状态");
        if (!(input.enabled() instanceof Boolean enabled)) throw new ApiError(400, "invalid_request", "账号状态必须是布尔值");
        accounts.setEnabled(user, Api.id(id), enabled);
    }
}
