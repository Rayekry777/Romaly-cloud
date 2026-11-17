package com.roamly.finance.result;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;

/** 与现有后端一致的资金服务错误信封。 */
@Schema(name = "FinanceErrorResult", description = "资金服务错误响应")
public record FinanceErrorResult(String code, String message, List<FinanceFieldError> fieldErrors) {
    public FinanceErrorResult {
        fieldErrors = fieldErrors == null ? List.of() : List.copyOf(fieldErrors);
    }

    public static FinanceErrorResult of(String code, String message) {
        return new FinanceErrorResult(code, message, List.of());
    }
}
