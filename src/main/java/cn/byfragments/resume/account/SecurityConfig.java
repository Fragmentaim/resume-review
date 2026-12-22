package cn.byfragments.resume.account;

import cn.byfragments.resume.common.Api;
import cn.byfragments.resume.common.ErrorBody;

import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.csrf.CsrfTokenRequestAttributeHandler;
import org.springframework.security.web.header.writers.ReferrerPolicyHeaderWriter.ReferrerPolicy;

import java.io.IOException;

@Configuration(proxyBeanMethods = false)
class SecurityConfig {
    @Bean
    SecurityContextRepository securityContexts() {
        return new HttpSessionSecurityContextRepository();
    }

    @Bean
    SecurityFilterChain security(HttpSecurity http, SecurityContextRepository contexts) throws Exception {
        var csrf = CookieCsrfTokenRepository.withHttpOnlyFalse();
        csrf.setCookieCustomizer(cookie -> cookie.sameSite("Strict"));
        return http
                .requestCache(cache -> cache.disable())
                .headers(headers -> headers.referrerPolicy(p -> p.policy(ReferrerPolicy.SAME_ORIGIN)))
                .csrf(c -> c.csrfTokenRepository(csrf)
                        .csrfTokenRequestHandler(new CsrfTokenRequestAttributeHandler()))
                .authorizeHttpRequests(auth -> auth
                        .dispatcherTypeMatchers(DispatcherType.ERROR, DispatcherType.ASYNC).permitAll()
                        .requestMatchers("/changed", "/model/**", "/runtime/**", "/mcp/**", "/v1/logs").denyAll()
                        .requestMatchers("/api/auth/code", "/api/auth/login", "/api/auth/csrf").permitAll()
                        .requestMatchers("/api/admin/**").hasAuthority("admin")
                        .requestMatchers("/api/**").authenticated()
                        .anyRequest().permitAll())
                .securityContext(c -> c.securityContextRepository(contexts))
                .exceptionHandling(errors -> errors
                        .authenticationEntryPoint((req, res, e) -> error(res, 401, "unauthorized", "请先登录"))
                        .accessDeniedHandler((req, res, e) -> error(res, 403, "forbidden", "无权执行此操作")))
                .logout(logout -> logout.logoutUrl("/api/auth/logout")
                        .logoutSuccessHandler((req, res, auth) -> res.setStatus(204)))
                .build();
    }

    private static void error(HttpServletResponse response, int status, String code, String message) throws IOException {
        response.setStatus(status);
        response.setContentType("application/json");
        Api.JSON.writeValue(response.getOutputStream(), new ErrorBody(code, message));
    }
}
