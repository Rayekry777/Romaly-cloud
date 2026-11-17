package com.roamly.product.result;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;

/** Monolith-compatible success envelope. */
@Schema(name = "Result", description = "统一成功响应")
public record Result<T>(String code, String message,
        @JsonInclude(JsonInclude.Include.ALWAYS) T data) {
    public static <T> Result<T> ok(T data) { return new Result<>("OK", "操作成功", data); }
}
