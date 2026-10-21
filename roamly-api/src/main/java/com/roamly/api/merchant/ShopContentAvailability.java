package com.roamly.api.merchant;

import io.swagger.v3.oas.annotations.media.Schema;

/** content门店动态列表所需的活动门店确认结果。 */
@Schema(description = "活动门店确认结果")
public record ShopContentAvailability(
        @Schema(type = "string", requiredMode = Schema.RequiredMode.REQUIRED) String id) {}
