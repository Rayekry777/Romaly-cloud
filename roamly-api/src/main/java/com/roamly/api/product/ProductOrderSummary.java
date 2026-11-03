package com.roamly.api.product;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.LocalDateTime;

/** 商品所有者提供的订单详情当前摘要，不包含Entity或购买资格结论。 */
@Schema(description = "订单详情当前商品摘要")
public record ProductOrderSummary(
        @Schema(type = "string") String id, @Schema(type = "string") String shopId,
        String title, String subtitle, Long payAmount, Long originalAmount,
        Integer stock, Integer soldCount, Integer perUserLimit, String productType,
        String status, LocalDateTime saleStartTime, LocalDateTime saleEndTime) {}
