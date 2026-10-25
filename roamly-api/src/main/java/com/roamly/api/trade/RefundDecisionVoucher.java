package com.roamly.api.trade;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

/** 驳回时恢复一张券所需的不可变退款申请快照。 */
@Schema(description = "退款审核券状态快照")
public record RefundDecisionVoucher(
        @NotBlank @Pattern(regexp = "[1-9]\\d{0,18}") String voucherId,
        boolean redeemed) {
}
