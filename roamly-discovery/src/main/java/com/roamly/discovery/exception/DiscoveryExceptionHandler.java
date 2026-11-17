package com.roamly.discovery.exception;

import com.roamly.discovery.result.DiscoveryErrorResult;
import com.roamly.discovery.result.DiscoveryFieldError;

import jakarta.validation.ConstraintViolationException;
import java.util.List;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.ServletRequestBindingException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

/** Maps discovery failures without exposing database or dependency details. */
@RestControllerAdvice
public class DiscoveryExceptionHandler {
    private static final Logger log = LoggerFactory.getLogger(DiscoveryExceptionHandler.class);

    @ExceptionHandler(DiscoveryBusinessException.class)
    public ResponseEntity<DiscoveryErrorResult> business(DiscoveryBusinessException exception) {
        return ResponseEntity.status(exception.status())
                .body(DiscoveryErrorResult.of(exception.code(), exception.getMessage()));
    }

    @ExceptionHandler(ConstraintViolationException.class)
    public ResponseEntity<DiscoveryErrorResult> constraint(ConstraintViolationException exception) {
        List<DiscoveryFieldError> fields = exception.getConstraintViolations().stream()
                .map(error -> new DiscoveryFieldError(error.getPropertyPath().toString(), error.getMessage()))
                .toList();
        return ResponseEntity.badRequest()
                .body(new DiscoveryErrorResult("VALIDATION_FAILED", "请求参数校验失败", fields));
    }

    @ExceptionHandler(HandlerMethodValidationException.class)
    public ResponseEntity<DiscoveryErrorResult> methodValidation(HandlerMethodValidationException exception) {
        List<DiscoveryFieldError> fields = exception.getParameterValidationResults().stream()
                .flatMap(result -> result.getResolvableErrors().stream().map(error -> new DiscoveryFieldError(
                        Objects.requireNonNullElse(result.getMethodParameter().getParameterName(), "parameter"),
                        Objects.requireNonNullElse(error.getDefaultMessage(), "参数格式错误"))))
                .toList();
        return ResponseEntity.badRequest()
                .body(new DiscoveryErrorResult("VALIDATION_FAILED", "请求参数校验失败", fields));
    }

    @ExceptionHandler({MethodArgumentTypeMismatchException.class, ServletRequestBindingException.class})
    public ResponseEntity<DiscoveryErrorResult> invalidParameter(Exception exception) {
        return ResponseEntity.badRequest()
                .body(DiscoveryErrorResult.of("INVALID_PARAMETER", "请求参数格式错误或缺失"));
    }

    @ExceptionHandler(NoResourceFoundException.class)
    public ResponseEntity<DiscoveryErrorResult> notFound(NoResourceFoundException exception) {
        return ResponseEntity.status(404).body(DiscoveryErrorResult.of("RESOURCE_NOT_FOUND", "资源不存在"));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<DiscoveryErrorResult> unexpected(Exception exception) {
        log.error("[店铺发现] 请求处理失败", exception);
        return ResponseEntity.internalServerError()
                .body(DiscoveryErrorResult.of("INTERNAL_ERROR", "服务器内部错误"));
    }
}
