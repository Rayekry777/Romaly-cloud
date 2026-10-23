package com.roamly.api.merchant;

import io.swagger.v3.oas.annotations.media.Schema;

/** trade执行购买判断时使用的最小门店营业事实。 */
@Schema(description = "交易门店营业确认")
public record ShopTradeAvailability(
        @Schema(type = "string", pattern = "^[1-9][0-9]*$", requiredMode = Schema.RequiredMode.REQUIRED)
        String shopId) {}
