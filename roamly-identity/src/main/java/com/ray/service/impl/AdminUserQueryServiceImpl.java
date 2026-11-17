package com.ray.service.impl;

import com.ray.entity.AdminUser;
import com.ray.enums.AdminRole;
import com.ray.enums.AdminStatus;
import com.ray.exception.BusinessException;
import com.ray.repository.AdminUserRepository;
import com.ray.result.PageResult;
import com.ray.service.AdminAuthService;
import com.ray.service.AdminUserQueryService;
import com.ray.utils.converter.IdUtils;
import com.ray.vo.AdminUserVO;
import org.springframework.stereotype.Service;

/** 保留单体治理查询的权限、筛选、分页与错误语义。 */
@Service
public class AdminUserQueryServiceImpl implements AdminUserQueryService {
    private final AdminUserRepository repository;
    private final AdminAuthService auth;

    public AdminUserQueryServiceImpl(AdminUserRepository repository, AdminAuthService auth) {
        this.repository = repository; this.auth = auth;
    }

    /** 先校验ADMIN_USER_MANAGE权限，再查询identity自有账号表。 */
    @Override
    public PageResult<AdminUserVO> list(String keyword, AdminRole role, AdminStatus status, int page, int size) {
        auth.requirePermission("ADMIN_USER_MANAGE");
        var result = repository.findPage(keyword, role, status, page, size);
        return new PageResult<>(result.items().stream().map(this::toView).toList(), page, size, result.total());
    }

    /** 权限校验优先于目标ID解析，避免向无权限角色暴露账号存在性。 */
    @Override
    public AdminUserVO get(String adminUserId) {
        auth.requirePermission("ADMIN_USER_MANAGE");
        return toView(repository.findById(IdUtils.parse(adminUserId, "adminUserId"))
            .orElseThrow(() -> BusinessException.notFound("ADMIN_USER_NOT_FOUND", "管理员账号不存在")));
    }

    private AdminUserVO toView(AdminUser admin) {
        AdminRole role = AdminRole.valueOf(admin.getRole());
        AdminStatus status = AdminStatus.valueOf(admin.getStatus());
        return new AdminUserVO(admin.getId().toString(), admin.getUsername(), admin.getDisplayName(),
            role, role.label(), status, status.label(), Boolean.TRUE.equals(admin.getForcePasswordChange()),
            admin.getLastLoginTime(), admin.getVersion(), admin.getCreateTime(), admin.getUpdateTime());
    }
}
