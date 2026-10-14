package com.ray.handler;

import com.ray.result.ErrorResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.servlet.resource.NoResourceFoundException;

@RestControllerAdvice
public class GlobalExceptionHandler {
    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    @ExceptionHandler(NoResourceFoundException.class)
    public ResponseEntity<ErrorResult> resourceNotFound(NoResourceFoundException exception) {
        return ResponseEntity.status(404).body(ErrorResult.of("RESOURCE_NOT_FOUND", "资源不存在"));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ErrorResult> unexpected(Exception exception) {
        log.error("[全局异常] 商户服务请求处理失败", exception);
        return ResponseEntity.internalServerError().body(ErrorResult.of("INTERNAL_ERROR", "服务器内部错误"));
    }
}
