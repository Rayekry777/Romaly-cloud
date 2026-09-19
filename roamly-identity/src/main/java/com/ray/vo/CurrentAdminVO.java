package com.ray.vo;

import com.ray.enums.AdminRole;
import com.ray.enums.AdminStatus;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;

/** 当前登录管理员摘要。 */
@Schema(description = "当前登录管理员")
public record CurrentAdminVO(String id, String username, String displayName, AdminRole role, String roleLabel,
    AdminStatus status, String statusLabel, List<String> permissions, boolean forcePasswordChange) {
    public CurrentAdminVO { permissions = List.copyOf(permissions); }
}
