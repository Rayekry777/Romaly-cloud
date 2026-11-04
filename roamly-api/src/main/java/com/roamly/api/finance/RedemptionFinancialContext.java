package com.roamly.api.finance;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.Objects;

/** 权威展示状态，不包含金额、支付渠道或退款原因；不能代替命令时的再次校验。 */
@Schema(description = "核销资金权威上下文")
public record RedemptionFinancialContext(
        @Schema(type = "string",requiredMode = Schema.RequiredMode.REQUIRED) String redemptionId,
        @Schema(type = "string",requiredMode = Schema.RequiredMode.REQUIRED) String voucherId,
        @Schema(type = "string",nullable = true,description = "按退款ID倒序取得的最近退款") String latestRefundId,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED,description = "仅最新退款是否成功") Boolean latestRefunded,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED,description = "仅最新退款是否满足单体展示活动状态") Boolean latestRefundActive,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED,description = "任意历史退款是否成功，供列表筛选") Boolean anyRefundSucceeded,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED,description = "核销事件是否已有结算明细，不筛批次状态") Boolean settled) {
    public RedemptionFinancialContext {
        Objects.requireNonNull(redemptionId,"redemptionId"); Objects.requireNonNull(voucherId,"voucherId");
        Objects.requireNonNull(latestRefunded,"latestRefunded"); Objects.requireNonNull(latestRefundActive,"latestRefundActive");
        Objects.requireNonNull(anyRefundSucceeded,"anyRefundSucceeded"); Objects.requireNonNull(settled,"settled");
    }
}
