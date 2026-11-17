package com.roamly.finance.vo;

import io.swagger.v3.oas.annotations.media.Schema;

/** 平台或商户资金摘要；全部金额单位为分。 */
@Schema(name = "MerchantFinanceSummaryVO", description = "资金摘要")
public record MerchantFinanceSummaryVO(
        Long frozenAmount,
        Long recognizedAmount,
        Long commissionAmount,
        Long netAmount,
        Long refundedAmount,
        Long pendingSettlementAmount,
        Long settledAmount) {}
