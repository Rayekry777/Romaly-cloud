package com.roamly.api.support;

import io.swagger.v3.oas.annotations.media.Schema;

/** finance确认退款归属后返回的最小订单链路。 */
@Schema(description = "客服建单的权威退款订单链路")
public record SupportRefundContext(
        @Schema(description = "退款资源对应订单ID") String refundOrderId) {
}
