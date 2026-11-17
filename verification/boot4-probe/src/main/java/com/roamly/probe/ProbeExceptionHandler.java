package com.roamly.probe;

import cn.dev33.satoken.exception.NotLoginException;
import java.util.List;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.*;

/** Preserves the existing error envelope in the compatibility probe. */
@RestControllerAdvice
public class ProbeExceptionHandler {
    @ExceptionHandler(NotLoginException.class)
    public ResponseEntity<ErrorResult> unauthorized(NotLoginException exception) {
        return ResponseEntity.status(401).body(new ErrorResult("UNAUTHORIZED", "登录已失效，请重新登录", List.of()));
    }
    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ErrorResult> validation(MethodArgumentNotValidException exception) {
        return ResponseEntity.badRequest().body(new ErrorResult("VALIDATION_FAILED", "请求参数校验失败",
                exception.getFieldErrors().stream().map(e -> new FieldError(e.getField(), e.getDefaultMessage())).toList()));
    }
    public record FieldError(String field, String message) {}
    public record ErrorResult(String code, String message, List<FieldError> fieldErrors) {
        public ErrorResult { fieldErrors = List.copyOf(fieldErrors); }
    }
}
