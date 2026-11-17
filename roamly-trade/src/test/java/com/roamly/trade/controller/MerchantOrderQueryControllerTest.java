package com.roamly.trade.controller;

import com.roamly.trade.service.MerchantOrderQueryService;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import com.roamly.trade.exception.BusinessException;
import com.roamly.trade.exception.GlobalExceptionHandler;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class MerchantOrderQueryControllerTest {
    @Test void validatesPageAndRetainsDefaultTwentyAndAuthorityErrors() throws Exception {
        var service = mock(MerchantOrderQueryService.class);
        var mvc = MockMvcBuilders.standaloneSetup(new MerchantOrderQueryController(service))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
        for (String query : new String[]{"page=0","size=0","size=101","page=abc"})
            mvc.perform(get("/v1/merchant/orders?" + query)).andExpect(status().isBadRequest());
        verifyNoInteractions(service);
        mvc.perform(get("/v1/merchant/orders")).andExpect(status().isOk());
        verify(service).list(null,1,20);
        when(service.list(null,1,20)).thenThrow(new BusinessException(403,"MERCHANT_FORBIDDEN","当前角色无权执行该操作"));
        mvc.perform(get("/v1/merchant/orders")).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("MERCHANT_FORBIDDEN"));
    }
}
