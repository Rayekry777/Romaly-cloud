package com.roamly.trade.controller;

import com.roamly.trade.security.MerchantRedemptionAccessInterceptor;
import com.roamly.trade.security.TradeAuthorityGateway;
import com.roamly.trade.service.MerchantRedemptionIncomeService;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import com.roamly.trade.exception.BusinessException;
import com.roamly.trade.exception.GlobalExceptionHandler;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class MerchantRedemptionIncomeControllerTest {
    @Test void invalidPositiveLongAndMissingRedemptionErrorsMatchBaseline() throws Exception {
        var service = mock(MerchantRedemptionIncomeService.class);
        var mvc = MockMvcBuilders.standaloneSetup(new MerchantRedemptionIncomeController(service))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
        for (String id : new String[]{"abc","0","-1","9223372036854775808"})
            mvc.perform(get("/v1/merchant/redemptions/" + id + "/income-breakdown")).andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("INVALID_ID"));
        verifyNoInteractions(service);
        when(service.get(9L)).thenThrow(BusinessException.notFound("REDEMPTION_NOT_FOUND","核销记录不存在"));
        mvc.perform(get("/v1/merchant/redemptions/9/income-breakdown")).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("REDEMPTION_NOT_FOUND"));
    }

    @Test void operatingGatePrecedesInvalidIdParsing() throws Exception {
        var service = mock(MerchantRedemptionIncomeService.class);
        var gateway = mock(TradeAuthorityGateway.class);
        when(gateway.requireMerchantRedemptionReader()).thenThrow(new BusinessException(403,"MERCHANT_ACCOUNT_DISABLED","商户账号已停用"));
        var mvc = MockMvcBuilders.standaloneSetup(new MerchantRedemptionIncomeController(service))
                .addInterceptors(new MerchantRedemptionAccessInterceptor(gateway))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
        mvc.perform(get("/v1/merchant/redemptions/abc/income-breakdown")).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("MERCHANT_ACCOUNT_DISABLED"));
        verifyNoInteractions(service); verify(gateway,never()).requireMerchantOrderReader();
    }
}
