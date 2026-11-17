package com.roamly.api.merchant;

import io.swagger.v3.oas.annotations.media.Schema;

/** 门店所有者提供的订单详情摘要，保留停用门店及原始首图文本。 */
@Schema(description = "订单详情当前门店摘要")
public record ShopOrderSummary(
        @Schema(type = "string") String id, String name,
        @Schema(type = "string") String typeId, String cover, String address, int score) {}
