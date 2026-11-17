package com.roamly.product.result;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;

/** Stable error envelope shared with the monolith contract. */
@Schema(name = "ErrorResult", description = "统一错误响应")
public record ErrorResult(String code, String message, List<FieldErrorDetail> fieldErrors) {
    public ErrorResult { fieldErrors = fieldErrors == null ? List.of() : List.copyOf(fieldErrors); }
    public static ErrorResult of(String code, String message) { return new ErrorResult(code, message, List.of()); }
}
