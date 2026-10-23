package com.roamly.api.product;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.LocalDateTime;

/** trade下单前读取的商品权威事实；门店状态仍由merchant权威判断。 */
@Schema(description = "交易商品购买快照")
public record ProductPurchaseSnapshot(
        String productId,
        String shopId,
        String productType,
        String title,
        String coverMediaId,
        Long priceAmount,
        Long merchantSubsidyAmount,
        Long platformDiscountAmount,
        Integer totalUseCount,
        Integer purchaseLimit,
        Integer availableStock,
        String reviewStatus,
        String saleStatus,
        LocalDateTime saleBeginTime,
        LocalDateTime saleEndTime,
        String validityType,
        LocalDateTime validBeginTime,
        LocalDateTime validEndTime,
        Integer validDays,
        Integer version) {}
