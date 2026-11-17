package com.roamly.trade.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.LocalDateTime;

/** 与单体公开契约一致的团购订单快照。 */
@Schema(name = "VoucherOrderVO", description = "团购订单")
public record VoucherOrderVO(
        @Schema(type = "string") String id,
        @Schema(type = "string") String orderNo,
        @Schema(type = "string") String userId,
        @Schema(type = "string") String shopId,
        @Schema(type = "string") String productId,
        String productTitle,
        Integer quantity,
        Long unitAmount,
        Long totalAmount,
        Long merchantSubsidyAmount,
        Long platformDiscountAmount,
        Long payAmount,
        String status,
        LocalDateTime createdTime,
        LocalDateTime paidTime,
        LocalDateTime cancelledTime,
        LocalDateTime expireTime,
        String productCover,
        String productType,
        String productTypeLabel,
        String orderSource,
        String dealChannel,
        String promoterRole,
        String promoterName,
        String contentAddress) {}
