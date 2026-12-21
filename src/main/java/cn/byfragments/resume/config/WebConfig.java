package cn.byfragments.resume.config;

import cn.byfragments.resume.account.AuthInterceptor;
import cn.byfragments.resume.common.ApiError;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.*;

@Configuration(proxyBeanMethods = false)
record WebConfig(AuthInterceptor auth) implements WebMvcConfigurer, HandlerInterceptor {
    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(this);
        registry.addInterceptor(auth).addPathPatterns("/api/**")
                .excludePathPatterns("/api/auth/code", "/api/auth/login", "/api/auth/logout");
    }

    @Override
    public boolean preHandle(HttpServletRequest req, HttpServletResponse res, Object handler) {
        res.setHeader("X-Content-Type-Options","nosniff");
        res.setHeader("Referrer-Policy","same-origin");
        res.setHeader("X-Frame-Options","DENY");
        String path = req.getRequestURI();
        if (path.startsWith("/api/")) {
            boolean stream = req.getMethod().equals("GET") && (path.endsWith("/team/events") || path.endsWith("/ocr"));
            res.setHeader("Cache-Control", stream ? "no-cache, no-transform" : "no-store");
            if (stream) res.setHeader("X-Accel-Buffering", "no");
        }
        String site = req.getHeader("Sec-Fetch-Site");
        if (!req.getMethod().equals("GET") && !req.getMethod().equals("HEAD")
                && ("cross-site".equals(site) || "same-site".equals(site)))
            throw new ApiError(403, "origin", "无法从当前页面提交此请求");
        if (req.getContentLengthLong() > 65536 && req.getContentType() != null
                && req.getContentType().regionMatches(true, 0, "application/json", 0, 16))
            throw new ApiError(400,"invalid_request","请求内容格式错误");
        return true;
    }

    @Override
    public void addViewControllers(ViewControllerRegistry registry) {
        for (String path : new String[]{"/","/admin","/documents/{id}"})
            registry.addViewController(path).setViewName("forward:/index.html");
    }
}
