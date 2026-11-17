package com.roamly.api.finance;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;

/** trade已验证归属的核销及用户券ID；finance不读取trade数据来反查绑定。 */
@Schema(description = "已授权核销及用户券引用")
public record RedemptionFinancialReference(
        @NotNull @Pattern(regexp = "^[1-9][0-9]{0,18}$")
        @Schema(type = "string",pattern = "^[1-9][0-9]{0,18}$",requiredMode = Schema.RequiredMode.REQUIRED) String redemptionId,
        @NotNull @Pattern(regexp = "^[1-9][0-9]{0,18}$")
        @Schema(type = "string",pattern = "^[1-9][0-9]{0,18}$",requiredMode = Schema.RequiredMode.REQUIRED) String voucherId) {}
