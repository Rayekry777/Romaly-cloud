package com.roamly.api.finance;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import java.time.LocalDateTime;

/** trade向finance提交的核销撤销命令，只携带定位原账本所需的不可变ID。 */
@Schema(description = "核销撤销账本命令")
public record RedemptionReversalCommand(
        @NotBlank @Pattern(regexp = "^[1-9][0-9]{0,18}$") String redemptionId,
        @NotBlank @Pattern(regexp = "^[1-9][0-9]{0,18}$") String orderId,
        @NotBlank @Pattern(regexp = "^[1-9][0-9]{0,18}$") String voucherId,
        @NotBlank @Pattern(regexp = "^[1-9][0-9]{0,18}$") String shopId,
        @NotNull LocalDateTime occurredAt) {}
