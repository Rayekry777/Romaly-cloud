package com.roamly.discovery.result;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;

/** Public error envelope aligned with the monolith. */
@Schema(name = "ErrorResult", description = "统一错误响应")
public record DiscoveryErrorResult(String code, String message, List<DiscoveryFieldError> fieldErrors) {
    public DiscoveryErrorResult {
        fieldErrors = fieldErrors == null ? List.of() : List.copyOf(fieldErrors);
    }

    public static DiscoveryErrorResult of(String code, String message) {
        return new DiscoveryErrorResult(code, message, List.of());
    }
}
