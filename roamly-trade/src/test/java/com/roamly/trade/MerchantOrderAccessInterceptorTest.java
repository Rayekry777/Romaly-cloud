package com.roamly.trade;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import com.ray.exception.BusinessException;
import com.ray.handler.GlobalExceptionHandler;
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
