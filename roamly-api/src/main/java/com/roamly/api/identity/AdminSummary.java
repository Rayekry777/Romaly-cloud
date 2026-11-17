package com.roamly.api.identity;

import io.swagger.v3.oas.annotations.media.Schema;

/** 历史审核展示使用的最小管理员摘要，不包含用户名、密码或会话信息。 */
@Schema(description = "受控管理员摘要")
public record AdminSummary(
        @Schema(type = "string", description = "字符串管理员ID") String id,
        @Schema(description = "管理员显示名") String displayName,
        @Schema(description = "当前固定角色") String role,
        @Schema(description = "当前账号状态") String status) {}
