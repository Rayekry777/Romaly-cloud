package com.roamly.api.trade;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Objects;

/** trade向finance返回的本店退款候选交易事实。 */
@Schema(description = "商户退款候选交易快照")
public record MerchantRefundCandidateSnapshot(
        @Schema(type = "string") String orderId,
        String productTitle,
        String status,
        Integer quantity,
        Long payAmount,
        @Schema(type = "string", nullable = true) String matchedVoucherId,
        List<Voucher> vouchers) {
    public MerchantRefundCandidateSnapshot {
        vouchers = List.copyOf(Objects.requireNonNull(vouchers, "vouchers"));
    }

    /** 一张候选券的履约事实与当前商品退款规则。 */
    public record Voucher(
            @Schema(type = "string") String voucherId,
            Integer sequenceNo,
            String voucherCodeLast4,
            String status,
            LocalDateTime expireTime,
            Boolean productExists,
            Boolean refundAnytime,
            Boolean refundExpired) {}
}
