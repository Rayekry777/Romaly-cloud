package com.roamly.identity.service.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.roamly.identity.dto.AdminUserCreateDTO;
import com.roamly.identity.dto.AdminUserUpdateDTO;
import com.roamly.identity.dto.AdminUserVersionDTO;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.roamly.identity.entity.AdminUser;
import com.roamly.identity.enums.AdminRole;
import com.roamly.identity.enums.AdminStatus;
import com.roamly.identity.exception.BusinessException;
import com.roamly.identity.mapper.AdminUserMapper;
import com.roamly.identity.service.AdminAuthService;
import com.roamly.identity.vo.AdminUserVO;
import com.roamly.identity.service.IdentityAdminAuditService;
import com.roamly.identity.event.IdentityAdminSessionEventStore;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.springframework.dao.DuplicateKeyException;

class AdminUserGovernanceServiceImplTest {
    private AdminUserMapper mapper;
    private AdminAuthService auth;
    private IdentityAdminAuditService audit;
    private IdentityAdminSessionEventStore sessionEvents;
    private AdminUserGovernanceServiceImpl service;

    @BeforeEach
    void setUp() {
        TableInfoHelper.initTableInfo(
            new MapperBuilderAssistant(new MybatisConfiguration(), "admin-governance-test"),
            AdminUser.class);
        mapper = mock(AdminUserMapper.class);
        auth = mock(AdminAuthService.class);
        audit = mock(IdentityAdminAuditService.class);
        sessionEvents = mock(IdentityAdminSessionEventStore.class);
        service = new AdminUserGovernanceServiceImpl(mapper, auth, audit, sessionEvents);
        when(auth.currentAdminId()).thenReturn(1L);
    }

    @Test
    void createNormalizesUsernameAndRequiresFirstPasswordChange() {
        when(mapper.selectCount(any())).thenReturn(0L);
        when(mapper.insert(any(AdminUser.class))).thenAnswer(invocation -> {
            AdminUser value = invocation.getArgument(0);
            value.setId(12L).setVersion(0);
            return 1;
        });
        when(mapper.selectById(12L)).thenReturn(admin(12L, AdminRole.MERCHANT_REVIEWER, AdminStatus.ACTIVE));

        AdminUserVO result = service.create(new AdminUserCreateDTO(" Reviewer.One ", "审核同学",
                AdminRole.MERCHANT_REVIEWER, "Password8"));

        ArgumentCaptor<AdminUser> captor = ArgumentCaptor.forClass(AdminUser.class);
        verify(mapper).insert(captor.capture());
        assertEquals("reviewer.one", captor.getValue().getUsername());
        assertTrue(captor.getValue().getForcePasswordChange());
        assertEquals("12", result.id());
    }

    @Test
    void concurrentUsernameConflictReturnsStableBusinessError() {
        when(mapper.selectCount(any())).thenReturn(0L);
        when(mapper.insert(any(AdminUser.class))).thenThrow(new DuplicateKeyException("duplicate username"));

        BusinessException exception = assertThrows(BusinessException.class,
                () -> service.create(new AdminUserCreateDTO("reviewer.one", "审核同学",
                        AdminRole.MERCHANT_REVIEWER, "Password8")));

        assertEquals(409, exception.status());
        assertEquals("ADMIN_USERNAME_ALREADY_EXISTS", exception.code());
        verify(audit).record(1L, "ADMIN_USER_CREATE", "ADMIN_USER",
                "b534938603b932efa19082f816c20930", "FAILED", "用户名冲突");
    }

    @Test
    void cannotDisableCurrentAccount() {
        BusinessException exception = assertThrows(BusinessException.class,
                () -> service.disable("1", new AdminUserVersionDTO(0)));
        assertEquals("ADMIN_SELF_DISABLE_FORBIDDEN", exception.code());
        verify(mapper, never()).update(any(), any());
    }

    @Test
    void cannotDisableLastActivePlatformAdmin() {
        when(auth.currentAdminId()).thenReturn(2L);
        when(mapper.selectById(1L)).thenReturn(admin(1L, AdminRole.PLATFORM_ADMIN, AdminStatus.ACTIVE));
        when(mapper.selectCount(any())).thenReturn(1L);

        BusinessException exception = assertThrows(BusinessException.class,
                () -> service.disable("1", new AdminUserVersionDTO(0)));
        assertEquals("LAST_PLATFORM_ADMIN_REQUIRED", exception.code());
        verify(mapper, never()).update(any(), any());
    }

    @Test
    void roleChangePublishesSessionInvalidation() {
        AdminUser before = admin(7L, AdminRole.MERCHANT_REVIEWER, AdminStatus.ACTIVE);
        AdminUser after = admin(7L, AdminRole.FINANCE, AdminStatus.ACTIVE).setVersion(1);
        when(mapper.selectById(7L)).thenReturn(before, after);
        when(mapper.update(any(), any())).thenReturn(1);

        service.update("7", new AdminUserUpdateDTO("财务", AdminRole.FINANCE, 0));

        verify(auth).invalidateAllSessions(7L);
        verify(sessionEvents).append(7L, 1, "ROLE_CHANGED");
    }

    @Test
    void displayNameOnlyUpdateKeepsExistingSession() {
        AdminUser before = admin(7L, AdminRole.MERCHANT_REVIEWER, AdminStatus.ACTIVE);
        AdminUser after = admin(7L, AdminRole.MERCHANT_REVIEWER, AdminStatus.ACTIVE).setVersion(1);
        when(mapper.selectById(7L)).thenReturn(before, after);
        when(mapper.update(any(), any())).thenReturn(1);

        service.update("7", new AdminUserUpdateDTO("新显示名", AdminRole.MERCHANT_REVIEWER, 0));

        verify(auth, never()).invalidateAllSessions(7L);
        verify(sessionEvents, never()).append(any(), anyLong(), any());
    }

    @Test
    void disablePublishesSessionInvalidationAfterSuccessfulStateChange() {
        when(auth.currentAdminId()).thenReturn(2L);
        when(mapper.selectById(7L)).thenReturn(admin(7L, AdminRole.MERCHANT_REVIEWER, AdminStatus.ACTIVE));
        when(mapper.update(any(), any())).thenReturn(1);

        service.disable("7", new AdminUserVersionDTO(0));

        verify(auth).invalidateAllSessions(7L);
        verify(sessionEvents).append(7L, 1, "ACCOUNT_DISABLED");
    }

    private AdminUser admin(Long id, AdminRole role, AdminStatus status) {
        return new AdminUser().setId(id).setUsername("admin" + id).setDisplayName("管理员")
                .setRole(role.name()).setStatus(status.name()).setForcePasswordChange(true).setVersion(0);
    }
}
