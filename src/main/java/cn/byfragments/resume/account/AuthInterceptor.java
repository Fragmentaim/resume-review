package cn.byfragments.resume.account;

import cn.byfragments.resume.common.ApiError;

import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.HandlerMapping;
import org.springframework.web.util.WebUtils;

@Component
public record AuthInterceptor(AccountService accounts) implements HandlerInterceptor {
    public static final String COOKIE = "resume_session";

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if (request.getDispatcherType() != DispatcherType.REQUEST) return true;
        var cookie = WebUtils.getCookie(request, COOKIE);
        if (cookie == null) throw new ApiError(401, "unauthorized", "请先登录");
        User user = accounts.authenticate(cookie.getValue());
        String route = (String) request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
        if (route.startsWith("/api/admin/") && !"admin".equals(user.role()))
            throw new ApiError(403, "forbidden", "需要管理员权限");
        request.setAttribute("user", user);
        return true;
    }
}
