package com.roamly.api.product;

import io.swagger.v3.oas.annotations.media.Schema;

/** 订单与退款读模型所需的当前商品展示及退款规则。 */
@Schema(description = "订单商品展示摘要")
public record ProductOrderPresentation(
        @Schema(type = "string") String productId,
        String productType, String productTypeLabel, String cover,
        String title, Boolean refundAnytime, Boolean refundExpired) {
    /** 保留既有订单查询测试和调用方的四参数构造入口。 */
    public ProductOrderPresentation(String productId, String productType,
            String productTypeLabel, String cover) {
        this(productId, productType, productTypeLabel, cover, null, null, null);
    }
}
