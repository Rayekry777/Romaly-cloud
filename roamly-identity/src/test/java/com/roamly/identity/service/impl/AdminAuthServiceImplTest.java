package com.roamly.identity.service.impl;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import cn.dev33.satoken.stp.StpLogic;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.roamly.identity.controller.AdminAuthController;
import com.roamly.identity.dto.AdminLoginDTO;
import com.roamly.identity.dto.AdminPasswordChangeDTO;
import com.roamly.identity.entity.AdminUser;
import com.roamly.identity.exception.BusinessException;
import com.roamly.identity.exception.GlobalExceptionHandler;
import com.roamly.identity.mapper.AdminUserMapper;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** 对原单体的认证依赖故障规则做定点注入，不中断共享测试Redis。 */
class AdminAuthServiceImplTest {
    private final AdminUserMapper mapper = mock(AdminUserMapper.class);
    private final StringRedisTemplate redis = mock(StringRedisTemplate.class);
    @SuppressWarnings("unchecked")
    private final ValueOperations<String, String> values = mock(ValueOperations.class);
    private final StpLogic sessions = mock(StpLogic.class);
    private final com.roamly.identity.event.IdentityAdminSessionEventStore sessionEvents =
        mock(com.roamly.identity.event.IdentityAdminSessionEventStore.class);
    private final RedisConnectionFailureException outage = new RedisConnectionFailureException("injected outage");
    private final AdminLoginDTO request = new AdminLoginDTO("admin", "Roamly123");
    private AdminAuthServiceImpl service;

    @BeforeEach void setUp() {
        TableInfoHelper.initTableInfo(
            new MapperBuilderAssistant(new MybatisConfiguration(), "admin-auth-test"), AdminUser.class);
        when(redis.opsForValue()).thenReturn(values);
        service = new AdminAuthServiceImpl(mapper, redis, sessions,
            mock(com.roamly.identity.service.IdentityAdminAuditService.class), sessionEvents);
    }

    @Test void failureCounterReadOutageReturns503WithoutIssuingSession() {
        when(values.get(anyString())).thenThrow(outage);
        assertUnavailable();
        verifyNoInteractions(mapper);
    }

    @Test void failureCounterWriteOutageReturns503WithoutIssuingSession() {
        when(values.increment(anyString())).thenThrow(outage);
        assertUnavailable();
    }

    @Test void failureCounterExpirationOutageReturns503WithoutIssuingSession() {
        when(values.increment(anyString())).thenReturn(1L);
        when(redis.expire(anyString(), eq(15L), eq(TimeUnit.MINUTES))).thenThrow(outage);
        assertUnavailable();
    }

    @Test void successfulPasswordCannotBypassCounterCleanupOutage() {
        when(mapper.selectOne(any())).thenReturn(new AdminUser().setId(7L).setUsername("admin")
            .setStatus("ACTIVE").setPasswordHash("$2a$10$G6hLqHvzx2zpA.jIIqth4eDd.A3zafy5cFx8SflOvSl4vRKcaktxO"));
        when(redis.delete(anyString())).thenThrow(outage);
        assertUnavailable();
    }

    @Test void corruptCounterRestartsTheOriginalFailureWindow() {
        when(values.get(anyString())).thenReturn("invalid-count");
        when(values.increment(anyString())).thenReturn(1L);
        BusinessException error = assertThrows(BusinessException.class, () -> service.login(request, "127.0.0.1"));
        assertEquals(401, error.status());
        assertEquals("AUTHENTICATION_FAILED", error.code());
        verify(redis).delete(anyString());
        verify(redis).expire(anyString(), eq(15L), eq(TimeUnit.MINUTES));
        verifyNoInteractions(sessions);
    }

    @Test void corruptCounterCleanupOutageStillRejectsAuthentication() {
        when(values.get(anyString())).thenReturn("invalid-count");
        when(redis.delete(anyString())).thenThrow(outage);
        assertUnavailable();
        verifyNoInteractions(mapper);
    }

    @Test void dependencyFailureUsesOriginalHttpErrorContract() throws Exception {
        when(values.get(anyString())).thenThrow(outage);
        MockMvcBuilders.standaloneSetup(new AdminAuthController(service))
            .setControllerAdvice(new GlobalExceptionHandler()).build()
            .perform(post("/v1/admin/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content("{\"username\":\"admin\",\"password\":\"Roamly123\"}"))
            .andExpect(status().isServiceUnavailable())
            .andExpect(jsonPath("$.code").value("ADMIN_AUTH_SERVICE_UNAVAILABLE"));
        verifyNoInteractions(sessions);
    }

    @Test void authorityByIdReadsCurrentRoleWithoutSessionContext() {
        when(mapper.selectById(7L)).thenReturn(new AdminUser().setId(7L).setUsername("admin")
            .setDisplayName("管理员").setRole("FINANCE").setStatus("ACTIVE")
            .setForcePasswordChange(false));

        var current = service.currentAdminById(7L);

        assertEquals("7", current.id());
        assertEquals("FINANCE", current.role().name());
        assertTrue(current.permissions().contains("SETTLEMENT_MANAGE"));
        verifyNoInteractions(sessions);
    }

    @Test void authorityByIdRejectsMissingOrDisabledAdministrator() {
        when(mapper.selectById(7L)).thenReturn(new AdminUser().setId(7L).setStatus("DISABLED"));

        for (Long id : java.util.List.of(7L, 8L)) {
            BusinessException error = assertThrows(BusinessException.class,
                    () -> service.currentAdminById(id));
            assertEquals(401, error.status());
            assertEquals("UNAUTHORIZED", error.code());
        }
        BusinessException missingId = assertThrows(BusinessException.class,
                () -> service.currentAdminById(null));
        assertEquals(401, missingId.status());
        verifyNoInteractions(sessions);
    }

    @Test void logoutPublishesLocalSseInvalidationWithoutExposingToken() {
        when(sessions.isLogin()).thenReturn(true);
        when(sessions.getLoginIdAsLong()).thenReturn(7L);

        service.logout();

        verify(sessions).logout();
        verify(sessionEvents).append(7L, 0, "LOGOUT");
    }

    @Test void logoutKeepsOriginalSuccessWhenEventStorageIsUnavailable() {
        when(sessions.isLogin()).thenReturn(true);
        when(sessions.getLoginIdAsLong()).thenReturn(7L);
        doThrow(new IllegalStateException("outbox unavailable"))
            .when(sessionEvents).append(7L, 0, "LOGOUT");

        assertDoesNotThrow(service::logout);

        verify(sessions).logout();
    }

    @Test void passwordChangePublishesCommittedSessionInvalidation() {
        when(sessions.getLoginIdAsLong()).thenReturn(7L);
        when(mapper.selectById(7L)).thenReturn(new AdminUser().setId(7L).setVersion(0)
            .setStatus("ACTIVE").setPasswordHash(cn.hutool.crypto.digest.BCrypt.hashpw("Password8")));
        when(mapper.update(any(), any())).thenReturn(1);

        service.changePassword(new AdminPasswordChangeDTO("Password8", "NewPassword9"));

        var ordered = inOrder(sessionEvents, sessions);
        ordered.verify(sessionEvents).append(7L, 1, "PASSWORD_CHANGED");
        ordered.verify(sessions).logout(7L);
    }

    private void assertUnavailable() {
        BusinessException error = assertThrows(BusinessException.class, () -> service.login(request, "127.0.0.1"));
        assertEquals(503, error.status());
        assertEquals("ADMIN_AUTH_SERVICE_UNAVAILABLE", error.code());
        assertSame(outage, error.getCause());
        verifyNoInteractions(sessions);
    }
}
