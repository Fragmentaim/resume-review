package cn.byfragments.resume.common;

import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import java.util.Map;

@RestControllerAdvice
final class ApiErrors {
    @ExceptionHandler(ApiError.class)
    ResponseEntity<?> error(ApiError e) {
        return ResponseEntity.status(e.status).body(Map.of("error", Map.of("code",e.code,"message",e.getMessage())));
    }

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    ResponseEntity<?> tooLarge() {
        return error(new ApiError(413,"file_size","文件大小不能超过 10 MB"));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    ResponseEntity<?> invalidBody() {
        return error(new ApiError(400,"invalid_request","请求内容格式错误"));
    }

    @ExceptionHandler({MissingServletRequestParameterException.class, MethodArgumentTypeMismatchException.class})
    ResponseEntity<?> invalidParameter() {
        return error(new ApiError(400, "invalid_request", "请求参数格式错误"));
    }

    @ExceptionHandler(NoResourceFoundException.class)
    ResponseEntity<?> missing(NoResourceFoundException e) {
        if (!e.getHttpMethod().matches("GET")) return ResponseEntity.status(405).build();
        return error(new ApiError(404,"not_found","接口不存在"));
    }
}
