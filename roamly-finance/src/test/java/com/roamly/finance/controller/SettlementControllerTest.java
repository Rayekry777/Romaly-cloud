package com.roamly.finance.controller;

import com.roamly.finance.exception.FinanceExceptionHandler;
import com.roamly.finance.service.FinanceSettlementService;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.roamly.finance.result.PageResult;
import com.roamly.finance.vo.SettlementBatchVO;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.validation.beanvalidation.LocalValidatorFactoryBean;

/** 固定管理员与商户结算查询的公开HTTP契约。 */
class SettlementControllerTest {
    @Test
    void exposesAdminAndMerchantListAndDetailContracts() throws Exception {
        FinanceSettlementService service = mock(FinanceSettlementService.class);
        var view = view();
        when(service.listAdmin(1, 20)).thenReturn(new PageResult<>(List.of(view), 1, 20, 1));
        when(service.getAdmin(91L)).thenReturn(view);
        when(service.listMerchant(2, 10)).thenReturn(new PageResult<>(List.of(view), 2, 10, 21));
        when(service.getMerchant(91L)).thenReturn(view);
        when(service.retryAdmin(91L, "retry-key-91")).thenReturn(view);
        MockMvc mvc = mvc(service);

        mvc.perform(get("/v1/admin/settlements"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].id").value("91"))
                .andExpect(jsonPath("$.data.items[0].totalAmount").value(8800));
        mvc.perform(get("/v1/admin/settlements/91"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.shopId").value("31"));
        mvc.perform(get("/v1/merchant/settlements?page=2&size=10"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.page").value(2))
                .andExpect(jsonPath("$.data.total").value(21));
        mvc.perform(get("/v1/merchant/settlements/91"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("SUCCEEDED"));
        mvc.perform(post("/v1/admin/settlements/91/retry")
                        .header("Idempotency-Key", "retry-key-91"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.id").value("91"));
    }

    @Test
    void preservesInvalidSettlementIdErrorCode() throws Exception {
        MockMvc mvc = mvc(mock(FinanceSettlementService.class));

        mvc.perform(get("/v1/admin/settlements/not-a-number"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_ID"));
        mvc.perform(get("/v1/merchant/settlements/0"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_ID"));
    }

    @Test
    void validatesPaginationBoundaries() throws Exception {
        MockMvc mvc = mvc(mock(FinanceSettlementService.class));

        mvc.perform(get("/v1/admin/settlements?page=0"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        mvc.perform(get("/v1/merchant/settlements?size=101"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    }

    @Test
    void validatesRetryIdAndIdempotencyKey() throws Exception {
        MockMvc mvc = mvc(mock(FinanceSettlementService.class));
        mvc.perform(post("/v1/admin/settlements/no/retry")
                        .header("Idempotency-Key", "retry-key-91"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_ID"));
        mvc.perform(post("/v1/admin/settlements/91/retry")
                        .header("Idempotency-Key", "short"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        mvc.perform(post("/v1/admin/settlements/91/retry"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.fieldErrors[0].field").value("Idempotency-Key"));
    }

    private SettlementBatchVO view() {
        return new SettlementBatchVO("91", "31", LocalDate.of(2026, 10, 27),
                "SUCCEEDED", 8800L, null, LocalDateTime.of(2026, 10, 27, 2, 1));
    }

    private MockMvc mvc(FinanceSettlementService service) {
        var validator = new LocalValidatorFactoryBean();
        validator.afterPropertiesSet();
        return MockMvcBuilders.standaloneSetup(new SettlementController(service))
                .setValidator(validator).setControllerAdvice(new FinanceExceptionHandler()).build();
    }
}
