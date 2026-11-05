package com.roamly.api.trade;

import io.swagger.v3.oas.annotations.media.Schema;

/** finance退款展示所需的最小订单与当前商品引用。 */
@Schema(description = "退款订单展示引用")
public record RefundOrderReference(
        @Schema(type = "string") String orderId,
        @Schema(type = "string") String productId,
        String productTitle) {}
