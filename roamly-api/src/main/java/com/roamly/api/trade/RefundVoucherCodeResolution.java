package com.roamly.api.trade;

import io.swagger.v3.oas.annotations.media.Schema;

/** 完整券码HMAC在指定门店下的受控解析结果。 */
@Schema(description = "退款券码解析结果")
public record RefundVoucherCodeResolution(
        @Schema(type = "string", nullable = true) String voucherId) {}
