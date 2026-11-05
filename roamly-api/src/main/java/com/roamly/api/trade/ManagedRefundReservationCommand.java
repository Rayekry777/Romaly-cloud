package com.roamly.api.trade;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** finance请求trade为商户或管理员来源预占退款券。 */
@Schema(description = "管理来源退款券预占命令")
public record ManagedRefundReservationCommand(
        @NotBlank @Pattern(regexp = "[1-9]\\d{0,18}") String refundId,
        @NotBlank @Pattern(regexp = "MERCHANT|ADMIN") String source,
        @NotBlank @Pattern(regexp = "[1-9]\\d{0,18}") String applicantId,
        @NotBlank @Pattern(regexp = "[1-9]\\d{0,18}") String orderId,
        @Pattern(regexp = "[1-9]\\d{0,18}") String shopId,
        @NotNull @Size(min = 1, max = 50)
        List<String> voucherIds,
        @NotNull @Size(max = 50)
        List<@Valid @NotBlank @Pattern(regexp = "[1-9]\\d{0,18}") String> activeVoucherIds,
        @NotNull LocalDateTime requestedAt) {
    public ManagedRefundReservationCommand {
        voucherIds = voucherIds == null ? null
                : Collections.unmodifiableList(new ArrayList<>(voucherIds));
        activeVoucherIds = activeVoucherIds == null ? null
                : Collections.unmodifiableList(new ArrayList<>(activeVoucherIds));
    }
}
