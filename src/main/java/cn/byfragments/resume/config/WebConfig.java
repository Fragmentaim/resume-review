package cn.byfragments.resume.config;

import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.context.annotation.Configuration;
import org.springframework.http.MediaType;
import org.springframework.session.web.http.CookieSerializer;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.HandlerMapping;
import org.springframework.web.servlet.config.annotation.*;

import java.util.Set;

@Configuration(proxyBeanMethods = false)
record WebConfig(CookieSerializer cookies) implements WebMvcConfigurer, HandlerInterceptor {
    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(this).addPathPatterns("/api/**");
    }

    @Override
    public boolean preHandle(HttpServletRequest req, HttpServletResponse res, Object handler) {
        if (req.getDispatcherType() == DispatcherType.REQUEST && req.getUserPrincipal() != null
                && !req.getRequestURI().equals("/api/auth/login")) {
            cookies.writeCookieValue(new CookieSerializer.CookieValue(req, res, req.getSession(false).getId()));
        }
        if (req.getAttribute(HandlerMapping.PRODUCIBLE_MEDIA_TYPES_ATTRIBUTE) instanceof Set<?> types
                && types.contains(MediaType.TEXT_EVENT_STREAM)) {
            res.setHeader("Cache-Control", "no-cache, no-transform");
            res.setHeader("X-Accel-Buffering", "no");
        }
        return true;
    }

    @Override
    public void addViewControllers(ViewControllerRegistry registry) {
        for (String path : new String[]{"/","/admin","/documents/{id}"})
            registry.addViewController(path).setViewName("forward:/index.html");
    }
}
