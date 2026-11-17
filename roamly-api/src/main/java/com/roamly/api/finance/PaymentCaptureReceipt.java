package com.roamly.api.finance;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.LocalDateTime;

/** finance完成支付事实命令后的权威回执。 */
@Schema(description = "支付事实回执")
public record PaymentCaptureReceipt(
        @Schema(description = "支付交易ID", example = "9100000001") String transactionId,
        @Schema(description = "订单ID", example = "9000000001") String orderId,
        @Schema(description = "支付渠道", allowableValues = "MOCK") String provider,
        @Schema(description = "支付状态", allowableValues = {"FAILED", "SUCCEEDED",
                "PARTIALLY_REFUNDED", "REFUNDED"}) String status,
        @Schema(description = "支付金额，单位分", example = "9900") Long amount,
        @Schema(description = "失败原因，成功时为空") String failureReason,
        @Schema(description = "支付事实发生时间") LocalDateTime occurredAt) {}
