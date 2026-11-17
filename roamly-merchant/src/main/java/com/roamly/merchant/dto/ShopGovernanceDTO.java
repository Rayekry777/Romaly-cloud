package com.roamly.merchant.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/** 门店状态治理命令。 */
@Schema(description="门店治理命令")
public record ShopGovernanceDTO(
        @NotNull @Min(0) @Schema(description="期望门店版本",example="0",minimum="0") Integer version,
        @NotBlank @Size(max=500) @Schema(description="治理原因",maxLength=500) String reason) {}
