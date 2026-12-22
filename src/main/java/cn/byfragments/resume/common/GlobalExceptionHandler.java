package cn.byfragments.resume.common;

import static cn.byfragments.resume.common.ErrorBody.response;

import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.MessageSource;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.mail.MailException;
import org.springframework.web.ErrorResponse;
import org.springframework.web.bind.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.method.annotation.*;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import java.util.Locale;

@Slf4j
@RestControllerAdvice
record GlobalExceptionHandler(MessageSource messages) {
    @ExceptionHandler
    ResponseEntity<ErrorBody> business(ApiError e) {
        return response(e.status, e.code, e.getMessage());
    }

    @ExceptionHandler
    ResponseEntity<ErrorBody> mail(MailException e, HttpServletResponse res) {
        log.error("验证码邮件发送失败", e);
        res.setHeader("Retry-After", "60");
        return response(502, "code_send_failed", "验证码邮件发送失败，请 60 秒后重试");
    }

    @ExceptionHandler({MethodArgumentNotValidException.class, HttpMessageNotReadableException.class,
            MissingServletRequestParameterException.class, MethodArgumentTypeMismatchException.class,
            HandlerMethodValidationException.class})
    ResponseEntity<ErrorBody> invalid(Exception e, Locale locale) {
        if (e instanceof MethodArgumentNotValidException invalid) {
            String code = invalid.getAllErrors().get(0).getDefaultMessage();
            String message = messages.getMessage(code, null, null, locale);
            if (message != null) return response(400, code, message);
        }
        String message = e instanceof HttpMessageNotReadableException ? "请求内容格式错误" : "请求参数格式错误";
        return response(400, "invalid_request", message);
    }

    @ExceptionHandler
    ResponseEntity<ErrorBody> missing(NoResourceFoundException e) {
        return e.getHttpMethod().matches("GET") ? response(404, "not_found", "接口不存在") : ResponseEntity.status(405).build();
    }

    @ExceptionHandler
    ResponseEntity<ErrorBody> unexpected(Exception e, HttpServletResponse res) throws Exception {
        if (res.isCommitted()) throw e;
        if (e instanceof MaxUploadSizeExceededException) return response(413, "file_size", "文件大小不能超过 10 MB");
        if (e instanceof ErrorResponse known && known.getStatusCode().is4xxClientError())
            return response(known.getStatusCode().value(), "invalid_request", "请求格式或方法错误");
        log.error("请求处理失败", e);
        return response(500, "internal_error", "服务暂时不可用，请稍后重试");
    }
}
