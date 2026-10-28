package com.roamly.api.support;

import io.swagger.v3.oas.annotations.media.Schema;

/** trade确认归属后返回的最小订单链路，不包含交易实体或敏感券码。 */
@Schema(description = "客服建单的权威交易订单链路")
public record SupportTradeContext(
        @Schema(description = "订单资源对应订单ID") String orderOrderId,
        @Schema(description = "用户券资源对应订单ID") String voucherOrderId,
        @Schema(description = "核销资源对应订单ID") String redemptionOrderId) {
}
