package com.roamly.api.trade;

import io.swagger.v3.oas.annotations.media.Schema;

/** 点评所需的最小真实核销资格，不包含订单、金额或券实体。 */
@Schema(description="消费认证资格")
public record ConsumptionEligibility(
        @Schema(requiredMode=Schema.RequiredMode.REQUIRED) boolean eligible,
        @Schema(type="string",nullable=true,pattern="^[1-9][0-9]*$") String latestRedeemedVoucherId) {}
