package com.roamly.merchant.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;

/** 管理员通过商户申请时提交的期望版本。 */
@Schema(description="商户申请通过命令")
public record MerchantApplicationApprovalDTO(
    @NotNull @Min(0)
    @Schema(description="期望申请版本",example="1",minimum="0",requiredMode=Schema.RequiredMode.REQUIRED)
    Integer version) {}
