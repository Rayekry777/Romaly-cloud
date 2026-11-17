package com.roamly.merchant.vo;

import io.swagger.v3.oas.annotations.media.Schema;

@Schema(name = "MerchantStaffVO", description = "商户员工")
public record MerchantStaffVO(
        @Schema(description = "员工账号 ID", type = "string") String id,
        @Schema(description = "完整手机号") String phone,
        @Schema(description = "昵称") String nickname,
        @Schema(description = "角色", allowableValues = {"MANAGER", "VERIFIER"}) String role,
        @Schema(description = "角色中文名") String roleLabel,
        @Schema(description = "账号状态", allowableValues = {"ACTIVE", "DISABLED"}) String status,
        @Schema(description = "状态中文名") String statusLabel) {}
