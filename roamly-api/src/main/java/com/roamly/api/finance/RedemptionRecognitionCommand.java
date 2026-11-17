package com.roamly.api.finance;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.PositiveOrZero;
import java.time.LocalDateTime;

/** trade向finance提交的一次核销金额快照，不包含用户或商户会话凭据。 */
@Schema(description = "核销收入确认命令")
public record RedemptionRecognitionCommand(
        @NotBlank @Pattern(regexp = "^[1-9][0-9]{0,18}$") String redemptionId,
        @NotBlank @Pattern(regexp = "^[1-9][0-9]{0,18}$") String orderId,
        @NotBlank @Pattern(regexp = "^[1-9][0-9]{0,18}$") String voucherId,
        @NotBlank @Pattern(regexp = "^[1-9][0-9]{0,18}$") String shopId,
        @Min(1) @Max(9999) Integer totalUseCount,
        @Min(1) @Max(9999) Integer useIndex,
        @NotNull @PositiveOrZero Long saleAmount,
        @NotNull @PositiveOrZero Long merchantSubsidyAmount,
        @NotNull @PositiveOrZero Long platformDiscountAmount,
        @NotNull @PositiveOrZero Long customerPaidAmount,
        @NotNull LocalDateTime occurredAt) {}
