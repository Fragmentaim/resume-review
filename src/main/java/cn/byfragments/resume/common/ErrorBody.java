package cn.byfragments.resume.common;

import org.springframework.http.ResponseEntity;

public record ErrorBody(Detail error) {
    public record Detail(String code, String message) {}

    public ErrorBody(String code, String message) {
        this(new Detail(code, message));
    }

    static ResponseEntity<ErrorBody> response(int status, String code, String message) {
        return ResponseEntity.status(status).body(new ErrorBody(code, message));
    }
}
