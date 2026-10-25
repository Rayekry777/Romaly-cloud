package com.roamly.api.finance;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.LocalDateTime;

/** finance固化的核销收入和服务费反向分录回执。 */
@Schema(description = "核销撤销账本回执")
public record RedemptionReversalReceipt(
        String redemptionId,
        Long reversedIncomeAmount,
        Long returnedServiceFeeAmount,
        LocalDateTime occurredAt) {}
