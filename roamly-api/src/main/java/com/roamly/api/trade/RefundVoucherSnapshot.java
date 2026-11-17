package com.roamly.api.trade;

import io.swagger.v3.oas.annotations.media.Schema;

/** 一张退款券在进入退款流程时固化的交易金额与履约快照。 */
@Schema(description = "退款券交易快照")
public record RefundVoucherSnapshot(
        String voucherId,
        Integer sequenceNo,
        boolean redeemed,
        Long saleAmount,
        Long customerPaidAmount,
        Long platformSubsidyAmount,
        Long merchantSubsidyAmount,
        Long serviceFeeAmount,
        Long refundableAmount,
        Long reversedIncomeAmount,
        Long refundedServiceFeeAmount) {
}
