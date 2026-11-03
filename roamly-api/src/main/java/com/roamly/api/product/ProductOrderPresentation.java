package com.roamly.api.product;

import io.swagger.v3.oas.annotations.media.Schema;

/** 订单列表所需的最小商品展示快照，不包含价格或交易判断。 */
@Schema(description = "订单商品展示摘要")
public record ProductOrderPresentation(
        @Schema(type = "string") String productId,
        String productType, String productTypeLabel, String cover) {}
