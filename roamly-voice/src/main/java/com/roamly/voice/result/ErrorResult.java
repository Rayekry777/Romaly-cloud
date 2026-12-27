package com.roamly.voice.result;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

/** 与单体保持一致的错误响应信封。 */
@Schema(name = "ErrorResult", description = "统一错误响应")
public record ErrorResult(String code, String message, List<FieldErrorDetail> fieldErrors) {
    public ErrorResult {
        fieldErrors = fieldErrors == null ? List.of() : List.copyOf(fieldErrors);
    }

    public static ErrorResult of(String code, String message) {
        return new ErrorResult(code, message, List.of());
    }
}
