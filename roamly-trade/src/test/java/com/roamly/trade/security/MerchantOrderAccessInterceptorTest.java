package com.roamly.trade.security;

import com.roamly.trade.controller.MerchantOrderQueryController;
import com.roamly.trade.service.MerchantOrderQueryService;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import com.roamly.trade.exception.BusinessException;
import com.roamly.trade.exception.GlobalExceptionHandler;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class MerchantOrderAccessInterceptorTest {
    @Test void operatingGatePrecedesInvalidPaginationAndSkipsController() throws Exception {
        var gateway = mock(TradeAuthorityGateway.class);
        var service = mock(MerchantOrderQueryService.class);
        when(gateway.requireMerchantOrderReader()).thenThrow(new BusinessException(403,"MERCHANT_ACCOUNT_DISABLED","商户账号已停用"));
        var mvc = MockMvcBuilders.standaloneSetup(new MerchantOrderQueryController(service))
                .addInterceptors(new MerchantOrderAccessInterceptor(gateway)).setControllerAdvice(new GlobalExceptionHandler()).build();
        mvc.perform(get("/v1/merchant/orders?size=101")).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("MERCHANT_ACCOUNT_DISABLED"));
        verifyNoInteractions(service);
    }
}
