package com.roamly.finance.controller;

import com.roamly.finance.exception.FinanceExceptionHandler;
import com.roamly.finance.service.MerchantFinanceService;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.roamly.finance.vo.MerchantFinanceSummaryVO;
import com.roamly.finance.vo.MerchantTodayFinanceVO;
import com.roamly.finance.vo.ServiceFeePolicyVO;
import java.time.LocalDateTime;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/** 固定商户资金摘要和服务费政策公开路径、operation响应与字符串ID。 */
class MerchantFinanceControllerTest {
    @Test
    void exposesSummaryAndServiceFeePolicy() throws Exception {
        MerchantFinanceService service = mock(MerchantFinanceService.class);
        when(service.summary()).thenReturn(new MerchantFinanceSummaryVO(
                10000L, 9000L, 500L, 8500L, 1200L, 8500L, 0L));
        when(service.serviceFeePolicy()).thenReturn(new ServiceFeePolicyVO(
                "41", "31", 625, "6.25%",
                "（商品售价 - 商家营销补贴）× 服务费率",
                LocalDateTime.of(2026, 10, 26, 9, 0), null));
        when(service.today(LocalDate.of(2026, 10, 27))).thenReturn(
                new MerchantTodayFinanceVO(LocalDate.of(2026, 10, 27), "Asia/Shanghai",
                        2L, 3L, 980L, 1200L, 100L, 80L, 900L, 55L, 1025L,
                        1L, 300L, 725L));
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new MerchantFinanceController(service))
                .setControllerAdvice(new FinanceExceptionHandler()).build();

        mvc.perform(get("/v1/merchant/finance/summary"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.frozenAmount").value(10000))
                .andExpect(jsonPath("$.data.netAmount").value(8500));
        mvc.perform(get("/v1/merchant/finance/service-fee-policy"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.ruleId").value("41"))
                .andExpect(jsonPath("$.data.shopId").value("31"))
                .andExpect(jsonPath("$.data.rateText").value("6.25%"));
        mvc.perform(get("/v1/merchant/finance/today").param("date", "2026-10-27"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.date").value("2026-10-27"))
                .andExpect(jsonPath("$.data.timezone").value("Asia/Shanghai"))
                .andExpect(jsonPath("$.data.redemptionAmount").value(980))
                .andExpect(jsonPath("$.data.netReceiptAmount").value(725));
        mvc.perform(get("/v1/merchant/finance/today").param("date", "bad-date"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    }
}
