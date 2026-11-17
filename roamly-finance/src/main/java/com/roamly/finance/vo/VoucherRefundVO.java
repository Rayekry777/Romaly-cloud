package com.roamly.finance.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.LocalDateTime;
import java.util.List;

/** 保持单体退款聚合响应字段和字符串ID语义。 */
@Schema(name = "VoucherRefundVO", description = "退款申请聚合与逐券结果")
public record VoucherRefundVO(
        @Schema(type = "string") String id,
        String voucherId,
        String orderId,
        Long amount,
        String status,
        String reasonCode,
        String reason,
        String description,
        String productTitle,
        String paymentChannel,
        String refundNo,
        String merchantOrderNo,
        LocalDateTime requestedTime,
        LocalDateTime processedTime,
        String source,
        String rejectReason,
        String failureCode,
        String failureMessage,
        String providerRefundNo,
        String decisionStatus,
        String executionStatus,
        String ticketId,
        LocalDateTime executionStartedTime,
        LocalDateTime lastFailureTime,
        Integer retryCount,
        @Schema(type = "string") String currentHandlerId,
        @Schema(type = "string") String reviewerAdminId,
        String reviewNote,
        Integer version,
        List<VoucherRefundItemVO> items) {
}
