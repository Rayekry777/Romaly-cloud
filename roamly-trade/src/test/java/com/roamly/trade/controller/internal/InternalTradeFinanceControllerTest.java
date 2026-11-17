package com.roamly.trade.controller.internal;

import com.roamly.trade.service.TradeFinanceSummaryService;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.roamly.api.trade.MerchantDailyRedemptionSummary;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/** 固定trade内部资金汇总路径、日期校验和最小响应。 */
class InternalTradeFinanceControllerTest {
    @Test
    void exposesDailySummaryAndRejectsInvalidDate() throws Exception {
        TradeFinanceSummaryService service = mock(TradeFinanceSummaryService.class);
        when(service.daily(31L, LocalDate.of(2026, 10, 27))).thenReturn(
                new MerchantDailyRedemptionSummary(2, 3, 1200, 100, 80, 900, 55, 1025));
        var mvc = MockMvcBuilders.standaloneSetup(
                new InternalTradeFinanceController(service)).build();

        mvc.perform(get("/internal/v1/finance/shops/31/days/2026-10-27/redemptions"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.redeemedVoucherCount").value(2))
                .andExpect(jsonPath("$.estimatedIncomeAmount").value(1025));
        mvc.perform(get("/internal/v1/finance/shops/31/days/not-a-date/redemptions"))
                .andExpect(status().isBadRequest());
    }
}
