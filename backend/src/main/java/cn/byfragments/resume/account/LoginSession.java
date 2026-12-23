package cn.byfragments.resume.account;

import cn.byfragments.resume.common.ApiError;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.stereotype.Component;

import java.util.List;

@Component
record LoginSession(AccountService accounts, SecurityContextRepository contexts) {
    User login(String email, String code, HttpServletRequest request, HttpServletResponse response) {
        var user = accounts.login(email, code);
        if (user == null) throw new ApiError(401, "invalid_code", "验证码错误或已失效，请重新获取");
        var previous = request.getSession(false);
        if (previous != null) previous.invalidate();

        var context = SecurityContextHolder.createEmptyContext();
        var roles = List.of(new SimpleGrantedAuthority(user.role()));
        context.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(user, null, roles));
        SecurityContextHolder.setContext(context);
        contexts.saveContext(context, request, response);
        return user;
    }
}
