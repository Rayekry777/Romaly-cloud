package com.roamly.merchant.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.*;

/** 管理员驳回商户申请时提交的期望版本和原因。 */
@Schema(description="商户申请驳回命令")
public record MerchantApplicationRejectionDTO(
    @NotNull @Min(0)
    @Schema(description="期望申请版本",example="1",minimum="0",requiredMode=Schema.RequiredMode.REQUIRED)
    Integer version,
    @NotBlank @Size(max=500)
    @Schema(description="驳回原因",maxLength=500,requiredMode=Schema.RequiredMode.REQUIRED)
    String reason) {}
