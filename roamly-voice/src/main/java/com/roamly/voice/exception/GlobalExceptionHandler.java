package com.roamly.voice.exception;

import com.roamly.voice.result.ErrorResult;
import com.roamly.voice.result.FieldErrorDetail;

import jakarta.validation.ConstraintViolationException;

import lombok.extern.slf4j.Slf4j;

import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.ServletRequestBindingException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.NoHandlerFoundException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import java.util.List;
import java.util.Objects;

/** 将交易业务、校验和未知异常转换为稳定公开错误结构。 */
@Slf4j
@RestControllerAdvice
public class GlobalExceptionHandler {
    @ExceptionHandler(BusinessException.class)
    public ResponseEntity<ErrorResult> business(BusinessException exception) {
        return ResponseEntity.status(exception.status()).contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                .body(ErrorResult.of(exception.code(), exception.getMessage()));
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ErrorResult> invalidBody(MethodArgumentNotValidException exception) {
        List<FieldErrorDetail> fields =
                exception.getBindingResult().getFieldErrors().stream()
                        .map(
                                error ->
                                        new FieldErrorDetail(
                                                error.getField(),
                                                Objects.requireNonNullElse(
                                                        error.getDefaultMessage(), "参数格式错误")))
                        .toList();
        return ResponseEntity.badRequest()
                .body(new ErrorResult("VALIDATION_FAILED", "请求参数校验失败", fields));
    }

    @ExceptionHandler(ConstraintViolationException.class)
    public ResponseEntity<ErrorResult> invalidParameter(ConstraintViolationException exception) {
        List<FieldErrorDetail> fields =
                exception.getConstraintViolations().stream()
                        .map(
                                error ->
                                        new FieldErrorDetail(
                                                error.getPropertyPath().toString(),
                                                error.getMessage()))
                        .toList();
        return ResponseEntity.badRequest()
                .body(new ErrorResult("VALIDATION_FAILED", "请求参数校验失败", fields));
    }

    @ExceptionHandler(HandlerMethodValidationException.class)
    public ResponseEntity<ErrorResult> invalidMethodParameter(
            HandlerMethodValidationException exception) {
        List<FieldErrorDetail> fields =
                exception.getParameterValidationResults().stream()
                        .flatMap(
                                result ->
                                        result.getResolvableErrors().stream()
                                                .map(
                                                        error ->
                                                                new FieldErrorDetail(
                                                                        Objects.requireNonNullElse(
                                                                                result.getMethodParameter()
                                                                                        .getParameterName(),
                                                                                "parameter"),
                                                                        Objects.requireNonNullElse(
                                                                                error
                                                                                        .getDefaultMessage(),
                                                                                "参数格式错误"))))
                        .toList();
        return ResponseEntity.badRequest()
                .body(new ErrorResult("VALIDATION_FAILED", "请求参数校验失败", fields));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ErrorResult> unreadableBody(HttpMessageNotReadableException exception) {
        return ResponseEntity.badRequest().body(ErrorResult.of("INVALID_REQUEST_BODY", "请求体格式错误"));
    }

    @ExceptionHandler({
        MethodArgumentTypeMismatchException.class,
        ServletRequestBindingException.class
    })
    public ResponseEntity<ErrorResult> invalidRequestParameter(Exception exception) {
        return ResponseEntity.badRequest().body(ErrorResult.of("INVALID_PARAMETER", "请求参数格式错误或缺失"));
    }

    @ExceptionHandler({NoResourceFoundException.class, NoHandlerFoundException.class})
    public ResponseEntity<ErrorResult> resourceNotFound(Exception exception) {
        return ResponseEntity.status(404).body(ErrorResult.of("RESOURCE_NOT_FOUND", "资源不存在"));
    }

    @ExceptionHandler(feign.FeignException.class)
    public ResponseEntity<ErrorResult> upstream(feign.FeignException e) {
        return switch (e.status()) {
            case 401 -> ResponseEntity.status(401).body(ErrorResult.of("UNAUTHORIZED", "请重新登录"));
            case 409 ->
                    ResponseEntity.status(409)
                            .body(ErrorResult.of("VOICE_CONFLICT", "状态已变化，请重新查询"));
            case 404 ->
                    ResponseEntity.status(404).body(ErrorResult.of("VOICE_NOT_FOUND", "暂未找到相关信息"));
            default ->
                    ResponseEntity.status(503)
                            .body(ErrorResult.of("VOICE_UNAVAILABLE", "业务暂不可用，请稍后再试"));
        };
    }

    /** 流已被客户端关闭时不能再写第二个响应体。 */
    @ExceptionHandler(org.springframework.web.context.request.async.AsyncRequestNotUsableException.class)
    public void clientDisconnected(org.springframework.web.context.request.async.AsyncRequestNotUsableException ignored) {
        // 后台任务仍可由同一用户按代次续读。
    }

    @ExceptionHandler(org.springframework.web.HttpMediaTypeNotAcceptableException.class)
    public ResponseEntity<Void> notAcceptable() {
        return ResponseEntity.status(406).build();
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ErrorResult> unexpected(Exception exception) {
        log.error("[语音助手] 请求处理失败，类型={}", exception.getClass().getSimpleName());
        return ResponseEntity.internalServerError()
                .body(ErrorResult.of("INTERNAL_ERROR", "服务器内部错误"));
    }
}
