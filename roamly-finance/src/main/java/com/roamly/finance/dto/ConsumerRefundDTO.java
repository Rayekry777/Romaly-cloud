package com.roamly.finance.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.util.List;

/** 消费者按订单选择一至五十张券申请退款。 */
public record ConsumerRefundDTO(
        @NotNull @Positive Long orderId,
        @NotNull @Size(min = 1, max = 50) List<@NotNull @Positive Long> voucherIds,
        @NotBlank @Pattern(regexp = "PLAN_CHANGED|BOUGHT_WRONG|SAFETY_CONCERN|REGRET|MISTOOK_DELIVERY|RULES_UNCLEAR|QUEUE_TOO_LONG|CANNOT_CONTACT_SHOP|SHOP_NOT_SERVING|OTHER")
        String reasonCode,
        @Size(max = 500) String description) {
}
