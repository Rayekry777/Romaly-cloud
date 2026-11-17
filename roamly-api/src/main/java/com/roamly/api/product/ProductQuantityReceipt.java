package com.roamly.api.product;

import io.swagger.v3.oas.annotations.media.Schema;

/** 商品数量命令提交后的权威回执。 */
@Schema(description = "商品数量命令回执")
public record ProductQuantityReceipt(
        String productId,
        Integer quantity,
        Integer availableStock,
        Integer soldCount,
        String saleStatus,
        Integer version) {}
