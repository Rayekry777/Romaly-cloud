package com.roamly.api.finance;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.PositiveOrZero;
import java.time.LocalDateTime;

/** trade提交给finance的支付事实最小命令。 */
@Schema(description = "支付事实命令")
public record PaymentCaptureCommand(
        @Schema(description = "订单ID", example = "9000000001",
                pattern = "[1-9][0-9]{0,18}", requiredMode = Schema.RequiredMode.REQUIRED)
        @NotBlank @Pattern(regexp = "[1-9][0-9]{0,18}") String orderId,
        @Schema(description = "消费者ID", example = "7000000001",
                pattern = "[1-9][0-9]{0,18}", requiredMode = Schema.RequiredMode.REQUIRED)
        @NotBlank @Pattern(regexp = "[1-9][0-9]{0,18}") String userId,
        @Schema(description = "订单门店快照ID", example = "4000000001",
                pattern = "[1-9][0-9]{0,18}", requiredMode = Schema.RequiredMode.REQUIRED)
        @NotBlank @Pattern(regexp = "[1-9][0-9]{0,18}") String shopId,
        @Schema(description = "支付金额，单位分", example = "9900", minimum = "0",
                requiredMode = Schema.RequiredMode.REQUIRED)
        @NotNull @PositiveOrZero Long amount,
        @Schema(description = "支付渠道", allowableValues = "MOCK",
                requiredMode = Schema.RequiredMode.REQUIRED)
        @NotBlank @Pattern(regexp = "MOCK") String provider,
        @Schema(description = "Mock支付结果", allowableValues = {"MOCK_SUCCESS", "MOCK_FAILURE"},
                requiredMode = Schema.RequiredMode.REQUIRED)
        @NotBlank @Pattern(regexp = "MOCK_SUCCESS|MOCK_FAILURE") String scenario,
        @Schema(description = "支付事实发生时间", requiredMode = Schema.RequiredMode.REQUIRED)
        @NotNull LocalDateTime occurredAt) {}
