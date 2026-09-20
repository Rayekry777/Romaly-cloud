package com.roamly.api.identity;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;

/** 通过当前会话与指定权限校验后的最小管理员授权摘要。 */
@Schema(description = "管理员权威授权摘要；调用方仍需执行资源归属校验")
public record AdminAuthority(
    @Schema(description = "字符串管理员ID", type = "string") String id,
    @Schema(description = "当前固定角色") String role,
    @Schema(description = "当前固定权限集合") List<String> permissions) {
    public AdminAuthority { permissions = List.copyOf(permissions); }
}
