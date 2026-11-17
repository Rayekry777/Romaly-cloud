package com.roamly.support.result;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;

/** 与单体一致的客服错误信封。 */
@Schema(name = "SupportErrorResult", description = "客服服务错误响应")
public record SupportErrorResult(String code, String message,
        List<SupportFieldError> fieldErrors) {
    public SupportErrorResult {
        fieldErrors = fieldErrors == null ? List.of() : List.copyOf(fieldErrors);
    }

    /** 创建无字段明细的错误响应。 */
    public static SupportErrorResult of(String code, String message) {
        return new SupportErrorResult(code, message, List.of());
    }
}
