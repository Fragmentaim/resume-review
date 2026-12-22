package cn.byfragments.resume.common;

import cn.byfragments.resume.account.MailDeliveryException;

import jakarta.servlet.http.HttpServletResponse;

import lombok.extern.slf4j.Slf4j;

import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.ErrorResponse;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import java.util.Map;

@Slf4j
@RestControllerAdvice
final class ApiErrors {
    @ExceptionHandler(ApiError.class)
    ResponseEntity<?> error(ApiError e) {
        return ResponseEntity.status(e.status).body(Map.of("error", Map.of("code",e.code,"message",e.getMessage())));
    }

    @ExceptionHandler(MailDeliveryException.class)
    ResponseEntity<?> mail(MailDeliveryException e, HttpServletResponse response) {
        log.error("验证码邮件发送失败", e);
        response.setHeader("Retry-After", "60");
        return error(new ApiError(502, "code_send_failed", "验证码邮件发送失败，请 60 秒后重试"));
    }

    @ExceptionHandler(Exception.class)
    ResponseEntity<?> unexpected(Exception e, HttpServletResponse response) throws Exception {
        if (response.isCommitted()) throw e;
        if (e instanceof ErrorResponse known && known.getStatusCode().is4xxClientError())
            return error(new ApiError(known.getStatusCode().value(), "invalid_request", "请求格式或方法错误"));
        log.error("请求处理失败", e);
        return error(new ApiError(500, "internal_error", "服务暂时不可用，请稍后重试"));
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    ResponseEntity<?> invalidBodyField(MethodArgumentNotValidException e) {
        if (e.hasFieldErrors("email")) return error(new ApiError(400, "invalid_email", "请输入有效邮箱"));
        if (e.hasFieldErrors("code")) return error(new ApiError(400, "invalid_code", "请输入六位数字验证码"));
        if (e.hasFieldErrors("enabled")) return error(new ApiError(400, "required", "请选择账号状态"));
        return invalidBody();
    }

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    ResponseEntity<?> tooLarge() {
        return error(new ApiError(413,"file_size","文件大小不能超过 10 MB"));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    ResponseEntity<?> invalidBody() {
        return error(new ApiError(400,"invalid_request","请求内容格式错误"));
    }

    @ExceptionHandler({MissingServletRequestParameterException.class, MethodArgumentTypeMismatchException.class,
            HandlerMethodValidationException.class})
    ResponseEntity<?> invalidParameter() {
        return error(new ApiError(400, "invalid_request", "请求参数格式错误"));
    }

    @ExceptionHandler(NoResourceFoundException.class)
    ResponseEntity<?> missing(NoResourceFoundException e) {
        if (!e.getHttpMethod().matches("GET")) return ResponseEntity.status(405).build();
        return error(new ApiError(404,"not_found","接口不存在"));
    }
}
