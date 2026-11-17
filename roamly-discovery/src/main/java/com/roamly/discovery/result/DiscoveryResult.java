package com.roamly.discovery.result;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;

/** Public success envelope aligned with existing Roamly APIs. */
@Schema(name = "Result", description = "统一成功响应")
public record DiscoveryResult<T>(String code, String message,
        @JsonInclude(JsonInclude.Include.ALWAYS) T data) {
    public static <T> DiscoveryResult<T> ok(T data) {
        return new DiscoveryResult<>("OK", "操作成功", data);
    }
}
