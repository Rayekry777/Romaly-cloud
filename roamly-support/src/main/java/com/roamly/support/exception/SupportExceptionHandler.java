package com.roamly.support.exception;

import com.roamly.support.result.SupportErrorResult;
import com.roamly.support.result.SupportFieldError;

import jakarta.validation.ConstraintViolationException;
import java.util.List;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.support.MissingServletRequestPartException;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

/** 将客服接口失败转换为稳定且不泄露内部细节的错误结构。 */
@RestControllerAdvice
public class SupportExceptionHandler {
    private static final Logger log = LoggerFactory.getLogger(SupportExceptionHandler.class);

    @ExceptionHandler(SupportBusinessException.class)
    public ResponseEntity<SupportErrorResult> business(SupportBusinessException exception) {
        return ResponseEntity.status(exception.status())
                .body(SupportErrorResult.of(exception.code(), exception.getMessage()));
    }

    @ExceptionHandler(ConstraintViolationException.class)
    public ResponseEntity<SupportErrorResult> invalidParameter(
            ConstraintViolationException exception) {
        List<SupportFieldError> fields = exception.getConstraintViolations().stream()
                .map(error -> new SupportFieldError(
                        error.getPropertyPath().toString(), error.getMessage()))
                .toList();
        return ResponseEntity.badRequest().body(
                new SupportErrorResult("VALIDATION_FAILED", "请求参数校验失败", fields));
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<SupportErrorResult> invalidBody(
            MethodArgumentNotValidException exception) {
        List<SupportFieldError> fields = exception.getBindingResult().getFieldErrors().stream()
                .map(error -> new SupportFieldError(error.getField(),
                        Objects.requireNonNullElse(error.getDefaultMessage(), "参数格式错误")))
                .toList();
        return ResponseEntity.badRequest().body(
                new SupportErrorResult("VALIDATION_FAILED", "请求参数校验失败", fields));
    }

    /** JSON枚举、数值或结构无法反序列化时保持公开400契约。 */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<SupportErrorResult> unreadableBody(
            HttpMessageNotReadableException exception) {
        return ResponseEntity.badRequest().body(
                SupportErrorResult.of("VALIDATION_FAILED", "请求体格式错误"));
    }

    @ExceptionHandler(HandlerMethodValidationException.class)
    public ResponseEntity<SupportErrorResult> invalidMethodParameter(
            HandlerMethodValidationException exception) {
        List<SupportFieldError> fields = exception.getParameterValidationResults().stream()
                .flatMap(result -> result.getResolvableErrors().stream().map(error ->
                        new SupportFieldError(Objects.requireNonNullElse(
                                result.getMethodParameter().getParameterName(), "parameter"),
                                Objects.requireNonNullElse(error.getDefaultMessage(), "参数格式错误"))))
                .toList();
        return ResponseEntity.badRequest().body(
                new SupportErrorResult("VALIDATION_FAILED", "请求参数校验失败", fields));
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<SupportErrorResult> invalidQueryValue(
            MethodArgumentTypeMismatchException exception) {
        return ResponseEntity.badRequest().body(new SupportErrorResult(
                "VALIDATION_FAILED", "请求参数校验失败",
                List.of(new SupportFieldError(exception.getName(), "参数格式错误"))));
    }

    /** multipart请求缺少文件字段时保持单体的公开400语义。 */
    @ExceptionHandler(MissingServletRequestPartException.class)
    public ResponseEntity<SupportErrorResult> missingRequestPart(
            MissingServletRequestPartException exception) {
        return ResponseEntity.badRequest().body(
                SupportErrorResult.of("INVALID_PARAMETER", "请求参数格式错误或缺失"));
    }

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ResponseEntity<SupportErrorResult> uploadTooLarge(
            MaxUploadSizeExceededException exception) {
        return ResponseEntity.status(413).body(
                SupportErrorResult.of("MEDIA_TOO_LARGE", "单张图片不能超过10MB"));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<SupportErrorResult> unexpected(Exception exception) {
        log.error("[客服服务] 请求处理失败", exception);
        return ResponseEntity.internalServerError()
                .body(SupportErrorResult.of("INTERNAL_ERROR", "服务器内部错误"));
    }
}
