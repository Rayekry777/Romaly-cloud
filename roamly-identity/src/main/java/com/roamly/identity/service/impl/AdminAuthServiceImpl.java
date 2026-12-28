package com.roamly.identity.service.impl;

import com.roamly.identity.service.IdentityAdminAuditService;
import com.roamly.identity.event.IdentityAdminSessionEventStore;
import cn.dev33.satoken.stp.SaTokenInfo;
import cn.dev33.satoken.stp.StpLogic;
import cn.hutool.crypto.digest.BCrypt;
import cn.hutool.crypto.digest.DigestUtil;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.roamly.identity.dto.AdminLoginDTO;
import com.roamly.identity.dto.AdminPasswordChangeDTO;
import com.roamly.identity.entity.AdminUser;
import com.roamly.identity.enums.AdminRole;
import com.roamly.identity.enums.AdminStatus;
import com.roamly.identity.exception.BusinessException;
import com.roamly.identity.mapper.AdminUserMapper;
import com.roamly.identity.service.AdminAuthService;
import com.roamly.identity.vo.AdminAuthTokenVO;
import com.roamly.identity.vo.CurrentAdminVO;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import lombok.extern.slf4j.Slf4j;

/** 基于独立 Sa-Token、BCrypt 和 Redis 失败窗口的管理员认证实现。 */
@Service
@Slf4j
public class AdminAuthServiceImpl implements AdminAuthService {
    private static final String FAILURE_PREFIX = "roamly:admin:login-failure:";
    private static final String DUMMY_HASH = "$2a$10$G6hLqHvzx2zpA.jIIqth4eDd.A3zafy5cFx8SflOvSl4vRKcaktxO";
    private final IdentityAdminAuditService audit;
    private final IdentityAdminSessionEventStore sessionEvents;
    private final AdminUserMapper mapper;
    private final StringRedisTemplate redis;
    private final StpLogic adminStpLogic;

    public AdminAuthServiceImpl(AdminUserMapper mapper, StringRedisTemplate redis,
        @Qualifier("adminStpLogic") StpLogic adminStpLogic, IdentityAdminAuditService audit,
        IdentityAdminSessionEventStore sessionEvents) {
        this.audit=audit;
        this.sessionEvents=sessionEvents;
        this.mapper = mapper; this.redis = redis; this.adminStpLogic = adminStpLogic;
    }

    /** 使用已验证的本地绑定，禁用账号不发放会话，强制改密仍受原有拦截器约束。 */
    @Override
    public AdminAuthTokenVO exchangeVerifiedTicket(long adminId) {
        AdminUser admin = mapper.selectById(adminId);
        if (admin == null || !AdminStatus.ACTIVE.name().equals(admin.getStatus())) {
            throw new BusinessException(403, "ADMIN_BINDING_DENIED", "该环境管理员不可用");
        }
        adminStpLogic.login(admin.getId(), 1800L);
        SaTokenInfo token = adminStpLogic.getTokenInfo();
        try {
            audit.record(adminId, "ADMIN_SSO_LOGIN", "ADMIN_USER", Long.toString(adminId), "SUCCEEDED", null);
        } catch (RuntimeException ex) {
            adminStpLogic.logout();
            throw ex;
        }
        return new AdminAuthTokenVO(token.getTokenValue(), token.getTokenTimeout(),
                Boolean.TRUE.equals(admin.getForcePasswordChange()));
    }

    /** 校验登录并签发只属于 ADMIN 域的令牌。 */
    @Override
    public AdminAuthTokenVO login(AdminLoginDTO request, String clientAddress) {
        String username = request.username().trim().toLowerCase(Locale.ROOT);
        String key = FAILURE_PREFIX + DigestUtil.sha256Hex(username + "|" + clientAddress).substring(0, 32);
        if (failures(key) >= 5) {
            audit.record(null,"ADMIN_LOGIN","ADMIN_USER",DigestUtil.sha256Hex(username).substring(0,32),"FAILED","登录尝试过于频繁");
            throw new BusinessException(429, "ADMIN_ACCOUNT_LOCKED", "登录失败次数过多，请15分钟后重试");
        }
        AdminUser admin = mapper.selectOne(Wrappers.<AdminUser>lambdaQuery().eq(AdminUser::getUsername, username));
        boolean match = BCrypt.checkpw(request.password(), admin == null ? DUMMY_HASH : admin.getPasswordHash());
        if (admin == null || !match || !AdminStatus.ACTIVE.name().equals(admin.getStatus())) {
            long count = registerFailure(key);
            audit.record(admin==null?null:admin.getId(),"ADMIN_LOGIN","ADMIN_USER",admin==null?DigestUtil.sha256Hex(username).substring(0,32):admin.getId().toString(),"FAILED","用户名、密码或账号状态无效");
            if (count >= 5) throw new BusinessException(429, "ADMIN_ACCOUNT_LOCKED", "登录失败次数过多，请15分钟后重试");
            throw new BusinessException(401, "AUTHENTICATION_FAILED", "用户名或密码错误");
        }
        clearFailures(key);
        adminStpLogic.login(admin.getId());
        mapper.update(null, Wrappers.<AdminUser>lambdaUpdate().eq(AdminUser::getId, admin.getId()).set(AdminUser::getLastLoginTime, LocalDateTime.now()));
        audit.record(admin.getId(),"ADMIN_LOGIN","ADMIN_USER",admin.getId().toString(),"SUCCEEDED",null);
        SaTokenInfo token = adminStpLogic.getTokenInfo();
        return new AdminAuthTokenVO(token.getTokenValue(), token.getTokenTimeout(), Boolean.TRUE.equals(admin.getForcePasswordChange()));
    }

    /** 返回当前管理员的最小公开摘要和固定权限。 */
    @Override
    public CurrentAdminVO currentAdmin() {
        AdminUser admin = requireCurrent();
        AdminRole role = AdminRole.valueOf(admin.getRole());
        AdminStatus status = AdminStatus.valueOf(admin.getStatus());
        return new CurrentAdminVO(admin.getId().toString(), admin.getUsername(), admin.getDisplayName(), role, role.label(), status, status.label(), permissions(role), Boolean.TRUE.equals(admin.getForcePasswordChange()));
    }

    /** 注销当前管理员令牌。 */
    @Override
    public void logout() {
        Long id=adminStpLogic.isLogin()?adminStpLogic.getLoginIdAsLong():null;
        adminStpLogic.logout();
        if (id != null) {
            try {
                sessionEvents.append(id, 0, "LOGOUT");
            } catch (RuntimeException exception) {
                log.warn("[管理员会话] 注销事实保存失败，adminId={}，failureType={}",
                    id, exception.getClass().getSimpleName());
            }
        }
        audit.record(id,"ADMIN_LOGOUT","ADMIN_USER",id==null?null:id.toString(),"SUCCEEDED",null);
    }

    /** 修改本人密码并使该管理员的全部会话失效。 */
    @Override
    @Transactional
    public void changePassword(AdminPasswordChangeDTO request) {
        AdminUser admin = requireCurrent();
        audit.record(admin.getId(),"ADMIN_PASSWORD_CHANGE","ADMIN_USER",admin.getId().toString(),"SUCCEEDED",null);
        if (!BCrypt.checkpw(request.currentPassword(), admin.getPasswordHash())) throw BusinessException.badRequest("CURRENT_PASSWORD_INVALID", "当前密码错误");
        if (BCrypt.checkpw(request.newPassword(), admin.getPasswordHash())) throw BusinessException.badRequest("PASSWORD_UNCHANGED", "新密码不能与当前密码相同");
        int updated = mapper.update(null, Wrappers.<AdminUser>lambdaUpdate().eq(AdminUser::getId, admin.getId()).eq(AdminUser::getVersion, admin.getVersion()).set(AdminUser::getPasswordHash, BCrypt.hashpw(request.newPassword(), BCrypt.gensalt(10))).set(AdminUser::getForcePasswordChange, false).set(AdminUser::getVersion, admin.getVersion() + 1));
        if (updated != 1) throw BusinessException.conflict("ADMIN_USER_STATUS_CONFLICT", "管理员账号已被其他操作修改");
        sessionEvents.append(admin.getId(), admin.getVersion() + 1, "PASSWORD_CHANGED");
        adminStpLogic.logout(admin.getId());
    }

    /** 强制改密账号仅可查询本人、修改密码或退出，不允许访问治理接口。 */
    @Override
    public void assertRequestAllowed(String method, String path) {
        CurrentAdminVO admin = currentAdmin();
        if (!admin.forcePasswordChange()) return;
        boolean allowed = ("GET".equals(method) && "/v1/admin/auth/me".equals(path))
            || ("PUT".equals(method) && "/v1/admin/auth/password".equals(path))
            || ("POST".equals(method) && "/v1/admin/auth/logout".equals(path));
        if (!allowed) throw BusinessException.forbidden("PASSWORD_CHANGE_REQUIRED", "请先修改初始或重置密码");
    }

    /** 按数据库当前账号角色检查固定权限，不信任调用方传入的角色。 */
    @Override
    public void requirePermission(String permission) {
        if (!currentAdmin().permissions().contains(permission)) {
            throw BusinessException.forbidden("ADMIN_FORBIDDEN", "当前管理员无权执行该操作");
        }
    }

    /** 返回当前管理员 ID，并执行账号状态与会话校验。 */
    @Override
    public Long currentAdminId() {
        return requireCurrent().getId();
    }

    /** 事件票据消费后按数据库事实重新确认管理员仍处于启用状态。 */
    @Override
    public CurrentAdminVO currentAdminById(Long adminId) {
        if (adminId == null) {
            throw new BusinessException(401, "UNAUTHORIZED", "登录已失效，请重新登录");
        }
        AdminUser admin = mapper.selectById(adminId);
        if (admin == null || !AdminStatus.ACTIVE.name().equals(admin.getStatus())) {
            throw new BusinessException(401, "UNAUTHORIZED", "登录已失效，请重新登录");
        }
        AdminRole role = AdminRole.valueOf(admin.getRole());
        AdminStatus status = AdminStatus.valueOf(admin.getStatus());
        return new CurrentAdminVO(admin.getId().toString(), admin.getUsername(), admin.getDisplayName(),
            role, role.label(), status, status.label(), permissions(role),
            Boolean.TRUE.equals(admin.getForcePasswordChange()));
    }

    /** 注销指定管理员的全部会话，供治理写操作在状态变更后调用。 */
    @Override
    public void invalidateAllSessions(Long adminId) {
        adminStpLogic.logout(adminId);
    }

    private AdminUser requireCurrent() {
        adminStpLogic.checkLogin();
        Long id = adminStpLogic.getLoginIdAsLong();
        AdminUser admin = mapper.selectById(id);
        if (admin == null || !AdminStatus.ACTIVE.name().equals(admin.getStatus())) {
            adminStpLogic.logout(); throw new BusinessException(401, "UNAUTHORIZED", "登录已失效，请重新登录");
        }
        return admin;
    }
    private long failures(String key) {
        try {
            String value = redis.opsForValue().get(key);
            if (value == null) return 0L;
            try {
                return Long.parseLong(value);
            } catch (NumberFormatException exception) {
                // 单体对损坏计数重新累计；缓存故障仍明确拒绝认证。
                redis.delete(key);
                return 0L;
            }
        } catch (DataAccessException exception) {
            throw authDependencyUnavailable(exception);
        }
    }

    private long registerFailure(String key) {
        try {
            Long count = redis.opsForValue().increment(key);
            if (count != null && count == 1L) redis.expire(key, 15, TimeUnit.MINUTES);
            return count == null ? 1L : count;
        } catch (DataAccessException exception) {
            throw authDependencyUnavailable(exception);
        }
    }

    private void clearFailures(String key) {
        try {
            redis.delete(key);
        } catch (DataAccessException exception) {
            throw authDependencyUnavailable(exception);
        }
    }

    private BusinessException authDependencyUnavailable(DataAccessException exception) {
        return new BusinessException(503, "ADMIN_AUTH_SERVICE_UNAVAILABLE", "管理员认证服务暂不可用", exception);
    }
    private List<String> permissions(AdminRole role) { return switch (role) {
        case PLATFORM_ADMIN -> List.of("DASHBOARD_READ", "ADMIN_USER_MANAGE", "MERCHANT_APPLICATION_REVIEW", "SHOP_GOVERN", "VOUCHER_REVIEW", "TRADE_READ", "REFUND_MANAGE", "COMMISSION_MANAGE", "SETTLEMENT_MANAGE", "AUDIT_READ", "CUSTOMER_SERVICE_READ", "CUSTOMER_SERVICE_MANAGE",
            "AI_READ", "AI_EDIT", "AI_PUBLISH", "AI_ROLLBACK", "STORAGE_READ", "STORAGE_MANAGE", "SUBSCRIPTION_MANAGE", "MONITOR_READ", "DIAGNOSTIC_READ", "ALERT_ACK");
        case MERCHANT_REVIEWER -> List.of("DASHBOARD_READ", "MERCHANT_APPLICATION_REVIEW", "SHOP_GOVERN", "VOUCHER_REVIEW");
        case FINANCE -> List.of("DASHBOARD_READ", "TRADE_READ", "REFUND_MANAGE", "COMMISSION_MANAGE", "SETTLEMENT_MANAGE");
        case CUSTOMER_SERVICE -> List.of("DASHBOARD_READ", "TRADE_READ", "REFUND_MANAGE", "CUSTOMER_SERVICE_READ", "CUSTOMER_SERVICE_MANAGE");
    }; }
}
