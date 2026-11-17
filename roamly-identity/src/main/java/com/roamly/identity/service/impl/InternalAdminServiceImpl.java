package com.roamly.identity.service.impl;

import com.roamly.identity.service.InternalAdminService;

import com.roamly.identity.exception.BusinessException;
import com.roamly.identity.service.AdminAuthService;
import com.roamly.identity.mapper.AdminUserMapper;
import com.roamly.api.identity.AdminAuthority;
import com.roamly.api.identity.AdminSummary;
import org.springframework.stereotype.Service;

/** 复用identity原管理员会话及数据库事实，禁止用投影判定授权。 */
@Service
public class InternalAdminServiceImpl implements InternalAdminService {
    private final AdminAuthService auth;
    private final AdminUserMapper mapper;
    public InternalAdminServiceImpl(AdminAuthService auth, AdminUserMapper mapper) {
        this.auth = auth;
        this.mapper = mapper;
    }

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

    /** 事件票据消费后按数据库事实重新确认管理员状态和权限。 */
    @Override
    public AdminAuthority authority(String adminId) {
        long id = positiveId(adminId);
        var current = auth.currentAdminById(id);
        return new AdminAuthority(current.id(), current.role().name(), current.permissions());
    }

    /** 历史审核记录可展示已停用账号，但不存在的ID保持404。 */
    @Override
    public AdminSummary summary(String adminId) {
        long id = positiveId(adminId);
        var admin = mapper.selectById(id);
        if (admin == null) throw BusinessException.notFound("ADMIN_NOT_FOUND", "管理员不存在");
        return new AdminSummary(admin.getId().toString(), admin.getDisplayName(), admin.getRole(), admin.getStatus());
    }

    private long positiveId(String adminId) {
        try {
            long id = Long.parseLong(adminId);
            if (id > 0) return id;
        } catch (NumberFormatException ignored) { }
        throw BusinessException.badRequest("INVALID_ID", "adminId必须是正整数字符串");
    }
}
