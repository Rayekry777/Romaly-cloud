package com.roamly.finance.controller;

import com.roamly.finance.exception.FinanceBusinessException;
import com.roamly.finance.exception.FinanceExceptionHandler;
import com.roamly.finance.security.AdminRefundBusinessFilter;
import com.roamly.finance.security.FinanceAdminAuthorityService;
import com.roamly.finance.security.FinanceMerchantAfterSalesAuthority;
import com.roamly.finance.security.MerchantAfterSalesBusinessFilter;
import com.roamly.finance.service.ManagedRefundService;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.roamly.finance.dto.AdminRefundDTO;
import com.roamly.finance.dto.MerchantRefundDTO;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.validation.beanvalidation.LocalValidatorFactoryBean;
import tools.jackson.databind.json.JsonMapper;

/** 覆盖三写入口、公开ID类型、说明边界及绑定前经营/管理员门禁。 */
class ManagedRefundControllerTest {
    private final ManagedRefundService service = mock(ManagedRefundService.class);
    private final LocalValidatorFactoryBean validator = validator();
    private MockMvc mvc() {
        return MockMvcBuilders.standaloneSetup(new ManagedRefundController(service))
                .setValidator(validator).setControllerAdvice(new FinanceExceptionHandler()).build();
    }
    @Test void routesBothCreatesAndRetryWithOriginalDtoTypes() throws Exception {
        var mvc = mvc();
        mvc.perform(post("/v1/admin/refunds").header("Idempotency-Key", "admin-key-001")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"orderId\":71,\"voucherIds\":[82,81,82],\"reasonCode\":\"OTHER\",\"description\":\"说明\"}"))
                .andExpect(status().isOk());
        verify(service).admin(new AdminRefundDTO(71L, List.of(82L, 81L, 82L), "OTHER", "说明"), "admin-key-001");
        mvc.perform(post("/v1/merchant/after-sales").header("Idempotency-Key", "merchant-key-001")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"orderId\":\"71\",\"voucherIds\":[\"82\"],\"reasonCode\":\"OTHER\"}"))
                .andExpect(status().isOk());
        verify(service).merchant(new MerchantRefundDTO("71", List.of("82"), "OTHER", null), "merchant-key-001");
        mvc.perform(post("/v1/admin/refunds/91/retry").header("Idempotency-Key", "retry-key-001"))
                .andExpect(status().isOk());
        verify(service).retry(91L, "retry-key-001");
    }
    @Test void descriptionAccepts100AndRejects101BeforeService() throws Exception {
        var mvc = mvc();
        for (String path : List.of("/v1/admin/refunds", "/v1/merchant/after-sales")) {
            String body = "{\"orderId\":\"71\",\"voucherIds\":[\"81\"],\"reasonCode\":\"OTHER\",\"description\":\"%s\"}";
            mvc.perform(post(path).header("Idempotency-Key", "boundary-key-001")
                            .contentType(MediaType.APPLICATION_JSON).content(body.formatted("说".repeat(100))))
                    .andExpect(status().isOk());
            mvc.perform(post(path).header("Idempotency-Key", "boundary-key-001")
                            .contentType(MediaType.APPLICATION_JSON).content(body.formatted("说".repeat(101))))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        }
        verify(service, times(1)).admin(any(), any());
        verify(service, times(1)).merchant(any(), any());
    }
    @Test void invalidRetryIdAndIdempotencyAre400() throws Exception {
        mvc().perform(post("/v1/admin/refunds/no-id/retry").header("Idempotency-Key", "retry-key-001"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_ID"));
        mvc().perform(post("/v1/admin/refunds/91/retry").header("Idempotency-Key", "short"))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(service);
    }
    @Test void accountGatesRunBeforeMalformedJsonOrIdBinding() throws Exception {
        var admin = mock(FinanceAdminAuthorityService.class);
        var merchant = mock(FinanceMerchantAfterSalesAuthority.class);
        doThrow(FinanceBusinessException.unauthorized("UNAUTHORIZED", "登录已失效，请重新登录"))
                .when(admin).businessAccess(any());
        doThrow(new FinanceBusinessException(403, "MERCHANT_SHOP_SUSPENDED", "所属门店当前不可经营"))
                .when(merchant).businessAccess(any());
        var mvc = MockMvcBuilders.standaloneSetup(new ManagedRefundController(service))
                .setControllerAdvice(new FinanceExceptionHandler()).setValidator(validator)
                .addFilters(new AdminRefundBusinessFilter(admin, JsonMapper.builder().build()),
                        new MerchantAfterSalesBusinessFilter(merchant, JsonMapper.builder().build())).build();
        mvc.perform(post("/v1/admin/refunds").contentType(MediaType.APPLICATION_JSON).content("{"))
                .andExpect(status().isUnauthorized());
        mvc.perform(post("/v1/admin/refunds/invalid/retry"))
                .andExpect(status().isUnauthorized());
        mvc.perform(post("/v1/merchant/after-sales").contentType(MediaType.APPLICATION_JSON).content("{"))
                .andExpect(status().isForbidden());
        verifyNoInteractions(service);
    }
    private static LocalValidatorFactoryBean validator() {
        var validator = new LocalValidatorFactoryBean(); validator.afterPropertiesSet(); return validator;
    }
}
