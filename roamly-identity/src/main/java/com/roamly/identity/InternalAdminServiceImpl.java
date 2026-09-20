package com.roamly.identity;

import com.ray.exception.BusinessException;
import com.ray.service.AdminAuthService;
import com.roamly.api.identity.AdminAuthority;
import org.springframework.stereotype.Service;

/** 复用identity原管理员会话及数据库事实，禁止用投影判定授权。 */
@Service
public class InternalAdminServiceImpl implements InternalAdminService {
    private final AdminAuthService auth;
    public InternalAdminServiceImpl(AdminAuthService auth) { this.auth = auth; }

    /** 管理员权限必须来自当前账号；强制改密账号不能通过内部接口绕过限制。 */
    @Override
    public AdminAuthority session(String permission) {
        var current = auth.currentAdmin();
        if (current.forcePasswordChange()) {
            throw BusinessException.forbidden("PASSWORD_CHANGE_REQUIRED", "请先修改初始或重置密码");
        }
        if (!current.permissions().contains(permission)) {
            throw BusinessException.forbidden("ADMIN_FORBIDDEN", "当前管理员无权执行该操作");
        }
        return new AdminAuthority(current.id(), current.role().name(), current.permissions());
    }
}
