package com.roamly.api.trade;

import io.swagger.v3.oas.annotations.media.Schema;

/** trade应用退款渠道终态后的权威订单售后回执。 */
@Schema(description = "退款渠道执行结果交易回执")
public record RefundExecutionResultReceipt(
        String refundId,
        String orderId,
        String result,
        String orderAfterSaleStatus,
        boolean fullyRefunded) {
}
