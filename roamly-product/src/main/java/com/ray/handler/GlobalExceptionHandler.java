package com.ray.handler;

import com.ray.exception.BusinessException;
import com.ray.result.ErrorResult;
import com.ray.result.FieldErrorDetail;
import jakarta.validation.ConstraintViolationException;
import java.util.List;
import java.util.Objects;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.ServletRequestBindingException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.resource.NoResourceFoundException;
import org.springframework.web.servlet.NoHandlerFoundException;

/** Converts product failures into the stable public error envelope. */
@Slf4j
@RestControllerAdvice
public class GlobalExceptionHandler {
    @ExceptionHandler(BusinessException.class)
    public ResponseEntity<ErrorResult> business(BusinessException exception) {
        return ResponseEntity.status(exception.status()).body(ErrorResult.of(exception.code(), exception.getMessage()));
    }
    @ExceptionHandler(ConstraintViolationException.class)
    public ResponseEntity<ErrorResult> invalidParameter(ConstraintViolationException exception) {
        List<FieldErrorDetail> fields = exception.getConstraintViolations().stream()
                .map(error -> new FieldErrorDetail(error.getPropertyPath().toString(), error.getMessage())).toList();
        return ResponseEntity.badRequest().body(new ErrorResult("VALIDATION_FAILED", "请求参数校验失败", fields));
    }
    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ErrorResult> invalidBody(MethodArgumentNotValidException exception) {
        List<FieldErrorDetail> fields = exception.getBindingResult().getFieldErrors().stream()
                .map(error -> new FieldErrorDetail(error.getField(),
                        Objects.requireNonNullElse(error.getDefaultMessage(), "参数格式错误")))
                .toList();
        return ResponseEntity.badRequest().body(new ErrorResult("VALIDATION_FAILED", "请求参数校验失败", fields));
    }
    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ErrorResult> unreadableBody(HttpMessageNotReadableException exception) {
        return ResponseEntity.badRequest().body(ErrorResult.of("INVALID_REQUEST_BODY", "请求体格式错误"));
    }
    @ExceptionHandler(HandlerMethodValidationException.class)
    public ResponseEntity<ErrorResult> invalidMethodParameter(HandlerMethodValidationException exception) {
        List<FieldErrorDetail> fields = exception.getParameterValidationResults().stream()
                .flatMap(result -> result.getResolvableErrors().stream().map(error -> new FieldErrorDetail(
                        Objects.requireNonNullElse(result.getMethodParameter().getParameterName(), "parameter"),
                        Objects.requireNonNullElse(error.getDefaultMessage(), "参数格式错误")))).toList();
        return ResponseEntity.badRequest().body(new ErrorResult("VALIDATION_FAILED", "请求参数校验失败", fields));
    }
    @ExceptionHandler({MethodArgumentTypeMismatchException.class, ServletRequestBindingException.class})
    public ResponseEntity<ErrorResult> invalidRequestParameter(Exception exception) {
        return ResponseEntity.badRequest().body(ErrorResult.of("INVALID_PARAMETER", "请求参数格式错误或缺失"));
    }
    @ExceptionHandler({NoResourceFoundException.class, NoHandlerFoundException.class})
    public ResponseEntity<ErrorResult> resourceNotFound(Exception exception) {
        return ResponseEntity.status(404).body(ErrorResult.of("RESOURCE_NOT_FOUND", "资源不存在"));
    }
    @ExceptionHandler(Exception.class)
    public ResponseEntity<ErrorResult> unexpected(Exception exception) {
        log.error("[商品服务] 请求处理失败", exception);
        return ResponseEntity.internalServerError().body(ErrorResult.of("INTERNAL_ERROR", "服务器内部错误"));
    }
}
