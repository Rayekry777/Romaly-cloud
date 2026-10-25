package com.roamly.api.trade;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.LocalDateTime;
import java.util.List;

/** finance请求trade锁定消费者退款券；金额与资格始终由trade权威返回。 */
@Schema(description = "消费者退款券预占命令")
public record RefundReservationCommand(
        @NotBlank @Pattern(regexp = "[1-9]\\d{0,18}") String refundId,
        @NotBlank @Pattern(regexp = "[1-9]\\d{0,18}") String userId,
        @Pattern(regexp = "[1-9]\\d{0,18}") String orderId,
        @NotNull @Size(min = 1, max = 50)
        List<@Valid @NotBlank @Pattern(regexp = "[1-9]\\d{0,18}") String> voucherIds,
        @NotNull LocalDateTime requestedAt) {
}
