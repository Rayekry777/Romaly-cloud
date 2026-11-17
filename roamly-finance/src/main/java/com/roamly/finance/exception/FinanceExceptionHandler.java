package com.roamly.finance.exception;

import com.roamly.finance.result.FinanceErrorResult;
import com.roamly.finance.result.FinanceFieldError;

import jakarta.validation.ConstraintViolationException;
import java.util.List;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

/** 将finance失败转换为稳定且不泄露内部细节的错误结构。 */
@RestControllerAdvice
public class FinanceExceptionHandler {
    private static final Logger log = LoggerFactory.getLogger(FinanceExceptionHandler.class);

    @ExceptionHandler(FinanceBusinessException.class)
    public ResponseEntity<FinanceErrorResult> business(FinanceBusinessException exception) {
        return ResponseEntity.status(exception.status())
                .body(FinanceErrorResult.of(exception.code(), exception.getMessage()));
    }

    @ExceptionHandler(ConstraintViolationException.class)
    public ResponseEntity<FinanceErrorResult> invalidParameter(ConstraintViolationException exception) {
        List<FinanceFieldError> fields = exception.getConstraintViolations().stream()
                .map(error -> new FinanceFieldError(error.getPropertyPath().toString(), error.getMessage()))
                .toList();
        return ResponseEntity.badRequest()
                .body(new FinanceErrorResult("VALIDATION_FAILED", "请求参数校验失败", fields));
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<FinanceErrorResult> invalidBody(MethodArgumentNotValidException exception) {
        List<FinanceFieldError> fields = exception.getBindingResult().getFieldErrors().stream()
                .map(error -> new FinanceFieldError(error.getField(),
                        Objects.requireNonNullElse(error.getDefaultMessage(), "参数格式错误")))
                .toList();
        return ResponseEntity.badRequest()
                .body(new FinanceErrorResult("VALIDATION_FAILED", "请求参数校验失败", fields));
    }

    @ExceptionHandler(HandlerMethodValidationException.class)
    public ResponseEntity<FinanceErrorResult> invalidMethodParameter(
            HandlerMethodValidationException exception) {
        List<FinanceFieldError> fields = exception.getParameterValidationResults().stream()
                .flatMap(result -> result.getResolvableErrors().stream().map(error ->
                        new FinanceFieldError(Objects.requireNonNullElse(
                                result.getMethodParameter().getParameterName(), "parameter"),
                                Objects.requireNonNullElse(error.getDefaultMessage(), "参数格式错误"))))
                .toList();
        return ResponseEntity.badRequest()
                .body(new FinanceErrorResult("VALIDATION_FAILED", "请求参数校验失败", fields));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<FinanceErrorResult> unreadable(HttpMessageNotReadableException exception) {
        return ResponseEntity.badRequest()
                .body(FinanceErrorResult.of("INVALID_REQUEST_BODY", "请求体格式错误"));
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<FinanceErrorResult> invalidQueryValue(
            MethodArgumentTypeMismatchException exception) {
        return ResponseEntity.badRequest().body(new FinanceErrorResult(
                "VALIDATION_FAILED", "请求参数校验失败",
                List.of(new FinanceFieldError(exception.getName(), "参数格式错误"))));
    }

    @ExceptionHandler(MissingRequestHeaderException.class)
    public ResponseEntity<FinanceErrorResult> missingRequestHeader(
            MissingRequestHeaderException exception) {
        return ResponseEntity.badRequest().body(new FinanceErrorResult(
                "VALIDATION_FAILED", "请求参数校验失败",
                List.of(new FinanceFieldError(exception.getHeaderName(), "请求头不能为空"))));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<FinanceErrorResult> unexpected(Exception exception) {
        log.error("[资金服务] 请求处理失败", exception);
        return ResponseEntity.internalServerError()
                .body(FinanceErrorResult.of("INTERNAL_ERROR", "服务器内部错误"));
    }
}
