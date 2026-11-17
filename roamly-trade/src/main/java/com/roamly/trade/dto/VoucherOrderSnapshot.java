package com.roamly.trade.dto;

import java.time.LocalDateTime;

/** trade自有订单事实及创建时不可变快照。 */
public record VoucherOrderSnapshot(
        Long id, Long userId, Long productId, Long shopId, String productTitle,
        Integer quantity, Long unitPrice, Long totalAmount, Long merchantSubsidyAmount,
        Long platformDiscountAmount, Long payAmount, String orderSource, String dealChannel,
        String status, String afterSaleStatus, LocalDateTime paymentExpireTime,
        String idempotencyKey, String requestFingerprint, LocalDateTime createTime,
        LocalDateTime payTime, LocalDateTime updateTime, String productType, String coverMediaId) {}
