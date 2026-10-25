package com.roamly.api.finance;

import io.swagger.v3.oas.annotations.media.Schema;

/** finance对订单既有支付事实的最小查询结果。 */
@Schema(description = "订单支付事实查询结果")
public record PaymentResolutionReceipt(
        @Schema(description = "是否已有可复用的支付事实") boolean resolved,
        @Schema(description = "既有支付事实；未命中时为空") PaymentCaptureReceipt payment) {}
