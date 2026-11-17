package com.roamly.support.result;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;

/** 与单体保持一致的成功响应信封。 */
@Schema(description = "统一成功响应")
public record Result<T>(String code, String message,
        @JsonInclude(JsonInclude.Include.ALWAYS) T data) {
    /** 创建成功响应。 */
    public static <T> Result<T> ok(T data) {
        return new Result<>("OK", "操作成功", data);
    }
}
