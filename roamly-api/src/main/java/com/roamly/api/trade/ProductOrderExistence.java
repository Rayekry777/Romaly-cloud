package com.roamly.api.trade;

import io.swagger.v3.oas.annotations.media.Schema;

/** trade对指定商品是否已有订单的最小权威回答。 */
@Schema(description = "商品订单存在性")
public record ProductOrderExistence(
        @Schema(description = "商品ID", example = "9007199254740993") String productId,
        @Schema(description = "是否至少存在一笔订单") boolean hasOrders) {}
