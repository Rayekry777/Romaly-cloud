package com.roamly.identity.service.impl;

import cn.hutool.crypto.digest.BCrypt;
import cn.hutool.crypto.digest.DigestUtil;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.roamly.identity.dto.AdminPasswordResetDTO;
import com.roamly.identity.dto.AdminUserCreateDTO;
import com.roamly.identity.dto.AdminUserUpdateDTO;
import com.roamly.identity.dto.AdminUserVersionDTO;
import com.roamly.identity.entity.AdminUser;
import com.roamly.identity.enums.AdminRole;
import com.roamly.identity.enums.AdminStatus;
import com.roamly.identity.exception.BusinessException;
import com.roamly.identity.mapper.AdminUserMapper;
import com.roamly.identity.service.AdminAuthService;
import com.roamly.identity.service.AdminUserGovernanceService;
import com.roamly.identity.utils.converter.IdUtils;
import com.roamly.identity.vo.AdminUserVO;
import com.roamly.identity.service.IdentityAdminAuditService;
import com.roamly.identity.event.IdentityAdminSessionEventStore;
import java.util.Locale;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 保留单体管理员治理规则、乐观锁和审计动作的 identity 实现。 */
@Service
public class AdminUserGovernanceServiceImpl implements AdminUserGovernanceService {
    private static final String ADMIN_USER_MANAGE = "ADMIN_USER_MANAGE";
    private final AdminUserMapper mapper;
    private final AdminAuthService auth;
    private final IdentityAdminAuditService audit;
    private final IdentityAdminSessionEventStore sessionEvents;

    public AdminUserGovernanceServiceImpl(AdminUserMapper mapper, AdminAuthService auth,
            IdentityAdminAuditService audit, IdentityAdminSessionEventStore sessionEvents) {
        this.mapper = mapper;
        this.auth = auth;
        this.audit = audit;
        this.sessionEvents = sessionEvents;
    }

    /** 创建启用且必须首次改密的管理员，用户名按单体规则归一化。 */
    @Override
    @Transactional
    public AdminUserVO create(AdminUserCreateDTO request) {
        auth.requirePermission(ADMIN_USER_MANAGE);
        Long actorId = auth.currentAdminId();
        String username = request.username().trim().toLowerCase(Locale.ROOT);
        if (mapper.selectCount(Wrappers.<AdminUser>lambdaQuery().eq(AdminUser::getUsername, username)) > 0) {
            audit.record(actorId, "ADMIN_USER_CREATE", "ADMIN_USER", digest(username), "FAILED", "用户名冲突");
            throw BusinessException.conflict("ADMIN_USERNAME_ALREADY_EXISTS", "管理员用户名已存在");
        }
        AdminUser admin = new AdminUser().setUsername(username)
                .setPasswordHash(BCrypt.hashpw(request.initialPassword(), BCrypt.gensalt(10)))
                .setDisplayName(request.displayName().trim()).setRole(request.role().name())
                .setStatus(AdminStatus.ACTIVE.name()).setForcePasswordChange(true)
                .setCreatedBy(actorId).setVersion(0);
        try {
            if (mapper.insert(admin) != 1) {
                throw new BusinessException(500, "ADMIN_USER_CREATE_FAILED", "管理员账号创建失败");
            }
        } catch (DuplicateKeyException exception) {
            audit.record(actorId, "ADMIN_USER_CREATE", "ADMIN_USER", digest(username), "FAILED", "用户名冲突");
            throw BusinessException.conflict("ADMIN_USERNAME_ALREADY_EXISTS", "管理员用户名已存在");
        }
        audit.record(actorId, "ADMIN_USER_CREATE", "ADMIN_USER", admin.getId().toString(), "SUCCEEDED", null);
        return view(mapper.selectById(admin.getId()));
    }

    /** 按乐观锁更新显示名和角色，并在角色变化时注销目标全部会话。 */
    @Override
    @Transactional
    public AdminUserVO update(String adminUserId, AdminUserUpdateDTO request) {
        auth.requirePermission(ADMIN_USER_MANAGE);
        Long actorId = auth.currentAdminId();
        Long targetId = parse(adminUserId);
        audit.record(actorId, "ADMIN_USER_UPDATE", "ADMIN_USER", targetId.toString(), "SUCCEEDED", null);
        AdminUser target = require(targetId);
        if (AdminRole.PLATFORM_ADMIN.name().equals(target.getRole())
                && request.role() != AdminRole.PLATFORM_ADMIN) {
            protectLastPlatformAdmin(target);
        }
        int affected = mapper.update(null, Wrappers.<AdminUser>lambdaUpdate().eq(AdminUser::getId, targetId)
                .eq(AdminUser::getVersion, request.version()).set(AdminUser::getDisplayName, request.displayName().trim())
                .set(AdminUser::getRole, request.role().name()).set(AdminUser::getVersion, request.version() + 1));
        requireUpdated(affected);
        if (!target.getRole().equals(request.role().name())) {
            sessionEvents.append(targetId, request.version() + 1, "ROLE_CHANGED");
            auth.invalidateAllSessions(targetId);
        }
        return view(require(targetId));
    }

    /** 仅允许从停用状态切换到启用，并使用版本条件防止覆盖并发修改。 */
    @Override
    @Transactional
    public void activate(String adminUserId, AdminUserVersionDTO request) {
        auth.requirePermission(ADMIN_USER_MANAGE);
        Long actorId = auth.currentAdminId();
        Long targetId = parse(adminUserId);
        audit.record(actorId, "ADMIN_USER_ACTIVATE", "ADMIN_USER", targetId.toString(), "SUCCEEDED", null);
        require(targetId);
        int affected = mapper.update(null, Wrappers.<AdminUser>lambdaUpdate().eq(AdminUser::getId, targetId)
                .eq(AdminUser::getVersion, request.version()).eq(AdminUser::getStatus, AdminStatus.DISABLED.name())
                .set(AdminUser::getStatus, AdminStatus.ACTIVE.name()).set(AdminUser::getVersion, request.version() + 1));
        requireUpdated(affected);
    }

    /** 停用账号前保护当前会话和最后一个有效平台超级管理员。 */
    @Override
    @Transactional
    public void disable(String adminUserId, AdminUserVersionDTO request) {
        auth.requirePermission(ADMIN_USER_MANAGE);
        Long actorId = auth.currentAdminId();
        Long targetId = parse(adminUserId);
        audit.record(actorId, "ADMIN_USER_DISABLE", "ADMIN_USER", targetId.toString(), "SUCCEEDED", null);
        if (actorId.equals(targetId)) throw BusinessException.conflict("ADMIN_SELF_DISABLE_FORBIDDEN", "不能停用当前登录账号");
        AdminUser target = require(targetId);
        protectLastPlatformAdmin(target);
        int affected = mapper.update(null, Wrappers.<AdminUser>lambdaUpdate().eq(AdminUser::getId, targetId)
                .eq(AdminUser::getVersion, request.version()).eq(AdminUser::getStatus, AdminStatus.ACTIVE.name())
                .set(AdminUser::getStatus, AdminStatus.DISABLED.name()).set(AdminUser::getVersion, request.version() + 1));
        requireUpdated(affected);
        sessionEvents.append(targetId, request.version() + 1, "ACCOUNT_DISABLED");
        auth.invalidateAllSessions(targetId);
    }

    /** 重置目标密码、保留首次改密标志并注销目标全部会话。 */
    @Override
    @Transactional
    public void resetPassword(String adminUserId, AdminPasswordResetDTO request) {
        auth.requirePermission(ADMIN_USER_MANAGE);
        Long actorId = auth.currentAdminId();
        Long targetId = parse(adminUserId);
        audit.record(actorId, "ADMIN_PASSWORD_RESET", "ADMIN_USER", targetId.toString(), "SUCCEEDED", null);
        require(targetId);
        int affected = mapper.update(null, Wrappers.<AdminUser>lambdaUpdate().eq(AdminUser::getId, targetId)
                .eq(AdminUser::getVersion, request.version())
                .set(AdminUser::getPasswordHash, BCrypt.hashpw(request.newPassword(), BCrypt.gensalt(10)))
                .set(AdminUser::getForcePasswordChange, true).set(AdminUser::getVersion, request.version() + 1));
        requireUpdated(affected);
        sessionEvents.append(targetId, request.version() + 1, "PASSWORD_RESET");
        auth.invalidateAllSessions(targetId);
    }

    private void protectLastPlatformAdmin(AdminUser target) {
        if (!AdminRole.PLATFORM_ADMIN.name().equals(target.getRole())
                || !AdminStatus.ACTIVE.name().equals(target.getStatus())) return;
        Long count = mapper.selectCount(Wrappers.<AdminUser>lambdaQuery().eq(AdminUser::getRole, AdminRole.PLATFORM_ADMIN.name())
                .eq(AdminUser::getStatus, AdminStatus.ACTIVE.name()));
        if (count != null && count <= 1) throw BusinessException.conflict("LAST_PLATFORM_ADMIN_REQUIRED", "必须保留至少一个有效的平台超级管理员");
    }

    private AdminUser require(Long id) {
        AdminUser admin = mapper.selectById(id);
        if (admin == null) throw BusinessException.notFound("ADMIN_USER_NOT_FOUND", "管理员账号不存在");
        return admin;
    }

    private void requireUpdated(int affected) {
        if (affected != 1) throw BusinessException.conflict("ADMIN_USER_STATUS_CONFLICT", "管理员账号已被其他操作修改");
    }

    private Long parse(String id) { return IdUtils.parse(id, "adminUserId"); }
    private String digest(String value) { return DigestUtil.sha256Hex(value).substring(0, 32); }

    private AdminUserVO view(AdminUser admin) {
        AdminRole role = AdminRole.valueOf(admin.getRole());
        AdminStatus status = AdminStatus.valueOf(admin.getStatus());
        return new AdminUserVO(admin.getId().toString(), admin.getUsername(), admin.getDisplayName(), role,
                role.label(), status, status.label(), Boolean.TRUE.equals(admin.getForcePasswordChange()),
                admin.getLastLoginTime(), admin.getVersion(), admin.getCreateTime(), admin.getUpdateTime());
    }
}
