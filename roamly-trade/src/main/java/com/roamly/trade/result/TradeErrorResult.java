package com.roamly.trade.result;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;

/** trade内部接口的稳定错误响应结构。 */
@Schema(description="错误响应")
public record TradeErrorResult(
        @Schema(requiredMode=Schema.RequiredMode.REQUIRED) String code,
        @Schema(requiredMode=Schema.RequiredMode.REQUIRED) String message,
        @Schema(requiredMode=Schema.RequiredMode.REQUIRED) List<FieldError> fieldErrors) {
    /** 字段校验错误。 */
    public record FieldError(String field,String message) {}
}
