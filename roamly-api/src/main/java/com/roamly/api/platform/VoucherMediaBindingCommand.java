package com.roamly.api.platform;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;

/** 准备团购商品完整媒体目标集合的内部命令。 */
public record VoucherMediaBindingCommand(
        @NotBlank @Pattern(regexp = "^[1-9][0-9]*$") String productId,
        @NotBlank @Pattern(regexp = "^[1-9][0-9]*$") String merchantAccountId,
        @Pattern(regexp = "^[1-9][0-9]*$") String coverMediaId,
        @Size(max = 9) List<@Pattern(regexp = "^[1-9][0-9]*$") String> detailMediaIds,
        @NotBlank @Size(max = 128) String operationId) {
    public VoucherMediaBindingCommand {
        detailMediaIds = detailMediaIds == null ? List.of() : List.copyOf(detailMediaIds);
    }
}
