package com.roamly.trade.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;

/** 商户确认一次核销所需的一次性预览令牌。 */
@Schema(name = "VoucherRedemptionConfirmDTO", description = "核销确认请求")
public record VoucherRedemptionConfirmDTO(
        @NotBlank @Schema(description = "核销预览令牌", example = "f52a2ddc69c345e7933162edb467ea33")
        String previewToken) {}
