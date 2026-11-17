package com.roamly.trade.security;

import com.roamly.trade.config.MerchantOrderWebConfiguration;
import com.roamly.trade.controller.AdminRedemptionQueryController;
import com.roamly.trade.repository.RedemptionDetailQueryRepository;
import com.roamly.trade.repository.RedemptionListQueryRepository;
import com.roamly.trade.service.RedemptionDetailQueryService;
import com.roamly.trade.service.RedemptionListQueryService;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.roamly.trade.exception.BusinessException;
import com.roamly.trade.exception.GlobalExceptionHandler;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;

/** 验证管理核销混合非法输入时的会话、改密、参数和具体权限优先级。 */
class RedemptionAdminAccessInterceptorTest {
    private final TradeAdminAuthorityService admins = mock(TradeAdminAuthorityService.class);
    private final TradeAuthorityGateway merchants = mock(TradeAuthorityGateway.class);
    private final RedemptionDetailQueryRepository detailRepository = mock(RedemptionDetailQueryRepository.class);
    private final RedemptionListQueryRepository listRepository = mock(RedemptionListQueryRepository.class);
    private final RedemptionFinancialAuthority finance = mock(RedemptionFinancialAuthority.class);
    private final RedemptionDetailQueryService details = new RedemptionDetailQueryService(detailRepository, merchants, admins, finance);
    private final RedemptionListQueryService lists = new RedemptionListQueryService(merchants, admins, listRepository, finance, details);

    private MockMvc mvc() {
        return MockMvcBuilders.standaloneSetup(new AdminRedemptionQueryController(details, lists))
                .addInterceptors(new RedemptionAdminAccessInterceptor(admins))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
    }

    @Test void expiredSessionWinsOverInvalidIdAndPageBinding() throws Exception {
        doThrow(new BusinessException(401, "UNAUTHORIZED", "登录已失效，请重新登录")).when(admins).current();
        var mvc = mvc();
        mvc.perform(get("/v1/admin/redemptions/abc")).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
        mvc.perform(get("/v1/admin/redemptions").param("page", "abc")).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
        verify(admins, times(2)).current();
        verifyNoInteractions(detailRepository, listRepository, finance, merchants);
    }

    @Test void requiredPasswordChangeWinsOverInvalidIdAndPageValidation() throws Exception {
        doThrow(new BusinessException(403, "PASSWORD_CHANGE_REQUIRED", "请先修改初始或重置密码")).when(admins).current();
        var mvc = mvc();
        mvc.perform(get("/v1/admin/redemptions/abc")).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("PASSWORD_CHANGE_REQUIRED"));
        mvc.perform(get("/v1/admin/redemptions").param("page", "0")).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("PASSWORD_CHANGE_REQUIRED"));
        verify(admins, times(2)).current();
        verifyNoInteractions(detailRepository, listRepository, finance, merchants);
    }

    @Test void roleDenialAllowsBadIdOrInvalidPageToFailBeforeConcretePermissionCheck() throws Exception {
        doThrow(new BusinessException(403, "ADMIN_FORBIDDEN", "当前管理员无权执行该操作")).when(admins).current();
        var mvc = mvc();
        mvc.perform(get("/v1/admin/redemptions/abc")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_ID"));
        mvc.perform(get("/v1/admin/redemptions").param("page", "0")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        mvc.perform(get("/v1/admin/redemptions").param("page", "abc")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_PARAMETER"));
        verify(admins, times(3)).current();
        verifyNoInteractions(detailRepository, listRepository, finance, merchants);
    }

    @Test void roleDenialIsRecheckedForValidParametersBeforeMissingResourceAndListReads() throws Exception {
        doThrow(new BusinessException(403, "ADMIN_FORBIDDEN", "当前管理员无权执行该操作")).when(admins).current();
        var mvc = mvc();
        mvc.perform(get("/v1/admin/redemptions/9")).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ADMIN_FORBIDDEN"));
        mvc.perform(get("/v1/admin/redemptions")).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ADMIN_FORBIDDEN"));
        verify(admins, times(4)).current();
        verifyNoInteractions(detailRepository, listRepository, finance, merchants);
    }

    @Test void authorityOutageIsNotSwallowedWhenInputIsInvalid() throws Exception {
        doThrow(new BusinessException(503, "ADMIN_AUTH_SERVICE_UNAVAILABLE", "管理员认证服务暂不可用")).when(admins).current();
        mvc().perform(get("/v1/admin/redemptions/abc")).andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("ADMIN_AUTH_SERVICE_UNAVAILABLE"));
        verifyNoInteractions(detailRepository, listRepository, finance, merchants);
    }

    @Test void onlyTheExactRoleDenialIsDeferredAndOtherHttpMethodsAreUntouched() {
        var interceptor = new RedemptionAdminAccessInterceptor(admins);
        var request = new MockHttpServletRequest("GET", "/v1/admin/redemptions/9");
        var response = new MockHttpServletResponse();
        for (var failure : List.of(new BusinessException(401, "ADMIN_FORBIDDEN", "wrong status"),
                new BusinessException(403, "OTHER_DENIED", "other denial"))) {
            doThrow(failure).when(admins).current();
            assertSame(failure, assertThrows(BusinessException.class, () -> interceptor.preHandle(request, response, new Object())));
        }
        clearInvocations(admins);
        for (String method : List.of("POST", "PUT", "DELETE", "HEAD", "OPTIONS")) {
            request.setMethod(method);
            assertTrue(interceptor.preHandle(request, response, new Object()));
        }
        verifyNoInteractions(admins);
    }

    @Test void mvcBootstrapKeepsBothFeignDependentAuthoritiesLazy() {
        var created = new AtomicInteger();
        new ApplicationContextRunner().withUserConfiguration(MerchantOrderWebConfiguration.class)
                .withBean("tradeAuthorityGateway", TradeAuthorityGateway.class, () -> {
                    created.incrementAndGet(); return mock(TradeAuthorityGateway.class);
                }, definition -> definition.setLazyInit(true))
                .withBean("tradeAdminAuthorityService", TradeAdminAuthorityService.class, () -> {
                    created.incrementAndGet(); return mock(TradeAdminAuthorityService.class);
                }, definition -> definition.setLazyInit(true))
                .run(context -> {
                    assertNull(context.getStartupFailure());
                    context.getBean(MerchantOrderWebConfiguration.class).addInterceptors(new InterceptorRegistry());
                    assertEquals(0, created.get(), "MVC setup must not initialize either Feign authority");
                });
    }
}
