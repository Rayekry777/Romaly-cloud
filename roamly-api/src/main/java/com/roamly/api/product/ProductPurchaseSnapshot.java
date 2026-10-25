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
        Boolean refundAnytime,
        Boolean refundExpired,
        Integer version) {
    /** 兼容无需退款规则的既有调用；生产快照必须显式传入两个规则。 */
    public ProductPurchaseSnapshot(String productId, String shopId, String productType,
            String title, String coverMediaId, Long priceAmount, Long merchantSubsidyAmount,
            Long platformDiscountAmount, Integer totalUseCount, Integer purchaseLimit,
            Integer availableStock, String reviewStatus, String saleStatus,
            LocalDateTime saleBeginTime, LocalDateTime saleEndTime, String validityType,
            LocalDateTime validBeginTime, LocalDateTime validEndTime, Integer validDays,
            Integer version) {
        this(productId, shopId, productType, title, coverMediaId, priceAmount,
                merchantSubsidyAmount, platformDiscountAmount, totalUseCount, purchaseLimit,
                availableStock, reviewStatus, saleStatus, saleBeginTime, saleEndTime,
                validityType, validBeginTime, validEndTime, validDays, false, false, version);
    }
}
