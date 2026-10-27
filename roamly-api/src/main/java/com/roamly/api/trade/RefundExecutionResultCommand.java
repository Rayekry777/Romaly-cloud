package com.roamly.api.trade;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.LocalDateTime;
import java.util.List;

/** finance渠道结果回写trade时使用的最小状态命令。 */
@Schema(description = "退款渠道执行结果交易命令")
public record RefundExecutionResultCommand(
        @NotBlank @Pattern(regexp = "[1-9]\\d{0,18}") String refundId,
        @NotBlank @Pattern(regexp = "[1-9]\\d{0,18}") String orderId,
        @NotBlank @Pattern(regexp = "SUCCEEDED|MANUAL_REQUIRED") String result,
        @NotNull @Size(min = 1, max = 50)
        List<@NotBlank @Pattern(regexp = "[1-9]\\d{0,18}") String> voucherIds,
        @NotNull LocalDateTime completedAt) {
    public RefundExecutionResultCommand {
        if (voucherIds != null) voucherIds = List.copyOf(voucherIds);
    }
}
