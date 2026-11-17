package com.roamly.finance.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.LocalDateTime;

/** 不可变资金账本展示模型；金额单位为分。 */
@Schema(name = "FundLedgerEntryVO", description = "不可变资金账本分录")
public record FundLedgerEntryVO(
        @Schema(type = "string") String id,
        @Schema(type = "string") String shopId,
        @Schema(type = "string") String orderId,
        @Schema(type = "string") String voucherId,
        String businessEventId,
        String entryType,
        String accountSide,
        Long amount,
        Integer commissionRateBps,
        Long serviceFeeBaseAmount,
        LocalDateTime occurredTime) {}
