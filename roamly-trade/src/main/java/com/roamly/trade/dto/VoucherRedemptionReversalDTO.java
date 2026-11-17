package com.roamly.trade.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** 商户核销撤销原因。 */
@Schema(description = "核销撤销请求")
public record VoucherRedemptionReversalDTO(
        @NotBlank @Size(max = 255) String reason) {}
