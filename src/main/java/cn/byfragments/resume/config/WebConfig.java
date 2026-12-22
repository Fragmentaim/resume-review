package cn.byfragments.resume.config;

import cn.byfragments.resume.common.ApiError;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@Configuration(proxyBeanMethods = false)
class WebConfig implements WebMvcConfigurer, HandlerInterceptor {
    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(this).addPathPatterns("/api/**");
    }

    @Override
    public boolean preHandle(HttpServletRequest req, HttpServletResponse res, Object handler) {
        if (handler instanceof HandlerMethod method && method.getMethod().getReturnType() == SseEmitter.class) {
            res.setHeader("Cache-Control", "no-cache, no-transform");
            res.setHeader("X-Accel-Buffering", "no");
        }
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
