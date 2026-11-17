package com.roamly.api.trade;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.LocalDateTime;
import java.util.List;

/** finance审核退款后，要求trade原子确认或释放已预占券的最小命令。 */
@Schema(description = "退款审核后的交易状态命令")
public record RefundDecisionCommand(
        @NotBlank @Pattern(regexp = "[1-9]\\d{0,18}") String refundId,
        @NotBlank @Pattern(regexp = "[1-9]\\d{0,18}") String orderId,
        @NotBlank @Pattern(regexp = "APPROVED|REJECTED") String decision,
        @NotNull @Size(min = 1, max = 50)
        List<@NotNull @Valid RefundDecisionVoucher> vouchers,
        boolean refreshOrderAfterSale,
        @NotNull LocalDateTime decidedAt) {
    public RefundDecisionCommand { vouchers = List.copyOf(vouchers); }
}
