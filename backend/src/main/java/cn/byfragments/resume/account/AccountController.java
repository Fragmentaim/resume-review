package cn.byfragments.resume.account;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;

import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.*;

import java.util.Locale;
import java.util.UUID;

@RestController
@RequestMapping("/api")
record AccountController(AccountService accounts, LoginSession sessions) {
    record CodeRequest(@NotBlank(message = "invalid_email") @Email(message = "invalid_email") @Size(max = 254, message = "invalid_email") String email) {
        CodeRequest { email = normalize(email); }
    }

    record LoginRequest(@NotBlank(message = "invalid_email") @Email(message = "invalid_email") @Size(max = 254, message = "invalid_email") String email,
                        @NotNull(message = "invalid_code") @Pattern(regexp = "[0-9]{6}", message = "invalid_code") String code) {
        LoginRequest {
            email = normalize(email);
            if (code != null) code = code.strip();
        }
    }

    record StatusRequest(@NotNull(message = "required") Boolean enabled) {}

    private static String normalize(String email) {
        return email == null ? null : email.strip().toLowerCase(Locale.ROOT);
    }

    @GetMapping("/auth/csrf")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void csrf(CsrfToken token) {
        token.getToken();
    }

    @PostMapping("/auth/code")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void sendCode(@Valid @RequestBody CodeRequest input) {
        accounts.sendCode(input.email());
    }

    @PostMapping("/auth/login")
    User login(@Valid @RequestBody LoginRequest input, HttpServletRequest request, HttpServletResponse response) {
        return sessions.login(input.email(), input.code(), request, response);
    }

    @GetMapping("/auth/me")
    User me(@AuthenticationPrincipal User user) {
        return user;
    }

    @GetMapping("/admin/users")
    UserPage users(@RequestParam(defaultValue = "") String q, @RequestParam(defaultValue = "") String status,
                   @RequestParam(defaultValue = "1") @Min(1) @Max(100000) int page,
                   @RequestParam(defaultValue = "20") @Min(1) @Max(100) int pageSize) {
        return accounts.search(q.strip(), status, page, pageSize);
    }

    @PatchMapping("/admin/users/{id}/status")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void setEnabled(@AuthenticationPrincipal User user, @PathVariable UUID id, @Valid @RequestBody StatusRequest input) {
        accounts.setEnabled(user, id, input.enabled());
    }
}
