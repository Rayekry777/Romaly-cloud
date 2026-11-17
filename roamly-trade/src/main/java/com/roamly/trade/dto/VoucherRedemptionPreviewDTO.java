package com.roamly.trade.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

/** 商户按十二位券码发起无业务写入的核销预览。 */
@Schema(description = "券码核销预览请求")
public record VoucherRedemptionPreviewDTO(
        @NotBlank
        @Pattern(regexp = "\\d{12}")
        @Schema(description = "十二位券码", example = "123456789012")
        String code) {}
