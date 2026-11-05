package com.roamly.api.trade;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

/** trade向finance返回消费者自有券所属订单的最小只读事实。 */
@Schema(description = "消费者退款券所属订单解析结果")
public record ConsumerRefundOrderResolution(
        @NotBlank @Pattern(regexp = "[1-9]\\d{0,18}") String orderId) {
}
