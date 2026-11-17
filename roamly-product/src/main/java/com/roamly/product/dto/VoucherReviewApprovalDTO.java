package com.roamly.product.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;

/** 管理端团购券审核通过命令。 */
@Schema(description = "管理端团购券审核通过命令")
public record VoucherReviewApprovalDTO(
        @NotNull
        @Min(0)
        @Schema(description = "期望商品版本", minimum = "0", requiredMode = Schema.RequiredMode.REQUIRED)
        Integer version) {}
