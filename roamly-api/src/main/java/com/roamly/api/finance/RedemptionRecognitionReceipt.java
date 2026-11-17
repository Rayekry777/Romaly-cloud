package com.roamly.api.finance;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.LocalDateTime;

/** finance固化的单次核销收入与服务费快照。 */
@Schema(description = "核销收入确认回执")
public record RedemptionRecognitionReceipt(
        String redemptionId,
        Long saleAmount,
        Long merchantSubsidyAmount,
        Long platformDiscountAmount,
        Long customerPaidAmount,
        Long serviceFeeBaseAmount,
        Integer serviceFeeRateBps,
        Long serviceFeeAmount,
        Long estimatedIncomeAmount,
        LocalDateTime occurredAt) {}
