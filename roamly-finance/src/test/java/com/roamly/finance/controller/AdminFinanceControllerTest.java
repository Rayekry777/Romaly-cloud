package com.roamly.finance.controller;

import com.roamly.finance.exception.FinanceExceptionHandler;
import com.roamly.finance.service.AdminFinanceService;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.roamly.finance.dto.CommissionRuleUpdateDTO;
import com.roamly.finance.result.PageResult;
import com.roamly.finance.vo.CommissionRuleVO;
import com.roamly.finance.vo.FundLedgerEntryVO;
import com.roamly.finance.vo.MerchantFinanceSummaryVO;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.validation.beanvalidation.LocalValidatorFactoryBean;

/** 固定管理端服务费、账本、资金总览和参数校验公开契约。 */
class AdminFinanceControllerTest {
    @Test
    void exposesCommissionLedgerAndSummaryContracts() throws Exception {
        AdminFinanceService service = mock(AdminFinanceService.class);
        LocalDateTime occurred = LocalDateTime.of(2026, 10, 27, 13, 30);
        var rule = new CommissionRuleVO("11", null, 500, occurred, null, 1);
        when(service.rule(null)).thenReturn(rule);
        when(service.update(null, new CommissionRuleUpdateDTO(650, 1), "fee-rule-key-001"))
                .thenReturn(new CommissionRuleVO("12", null, 650, occurred, null, 2));
        when(service.ledger(1, 20)).thenReturn(new PageResult<>(List.of(
                new FundLedgerEntryVO("21", "31", "41", "51", "ORDER-41",
                        "PAYMENT_FROZEN", "CREDIT", 9980L, null, null, occurred)),
                1, 20, 1));
        when(service.summary()).thenReturn(new MerchantFinanceSummaryVO(
                9980L, 9000L, 500L, 8500L, 1000L, 8500L, 0L));
        MockMvc mvc = mvc(service);

        mvc.perform(get("/v1/admin/commission-rules"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.id").value("11"))
                .andExpect(jsonPath("$.data.rateBps").value(500));
        mvc.perform(put("/v1/admin/commission-rules")
                        .header("Idempotency-Key", "fee-rule-key-001")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"rateBps\":650,\"version\":1}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.id").value("12"))
                .andExpect(jsonPath("$.data.version").value(2));
        mvc.perform(get("/v1/admin/ledger-entries"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].businessEventId").value("ORDER-41"))
                .andExpect(jsonPath("$.data.items[0].amount").value(9980))
                .andExpect(jsonPath("$.data.total").value(1));
        mvc.perform(get("/v1/admin/finance/summary"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.netAmount").value(8500));
    }

    @Test
    void validatesBodyAndIdempotencyKey() throws Exception {
        MockMvc mvc = mvc(mock(AdminFinanceService.class));
        mvc.perform(put("/v1/admin/commission-rules")
                        .header("Idempotency-Key", "short")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"rateBps\":10001,\"version\":0}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    }

    private MockMvc mvc(AdminFinanceService service) {
        var validator = new LocalValidatorFactoryBean();
        validator.afterPropertiesSet();
        return MockMvcBuilders.standaloneSetup(new AdminFinanceController(service))
                .setValidator(validator).setControllerAdvice(new FinanceExceptionHandler()).build();
    }
}
