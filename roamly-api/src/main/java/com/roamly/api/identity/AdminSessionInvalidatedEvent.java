package com.roamly.api.identity;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import io.swagger.v3.oas.annotations.media.Schema;

/** 管理员会话失效事实；不携带Token、密码或权限快照。 */
@Schema(description = "已提交的管理员会话失效事实")
public record AdminSessionInvalidatedEvent(
        @NotNull @Pattern(regexp = "[1-9][0-9]{0,18}")
        @Schema(type = "string", requiredMode = Schema.RequiredMode.REQUIRED) String adminId,
        @NotNull @Pattern(regexp = "LOGOUT|PASSWORD_CHANGED|ROLE_CHANGED|ACCOUNT_DISABLED|PASSWORD_RESET")
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String reason) {
}
