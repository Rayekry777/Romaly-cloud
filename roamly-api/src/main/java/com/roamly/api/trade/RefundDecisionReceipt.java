package com.roamly.api.trade;

import io.swagger.v3.oas.annotations.media.Schema;

/** trade完成退款审核状态同步后的权威回执。 */
@Schema(description = "退款审核交易状态回执")
public record RefundDecisionReceipt(
        String refundId,
        String orderId,
        String decision,
        String orderAfterSaleStatus) {
}
