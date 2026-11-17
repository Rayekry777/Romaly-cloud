package com.roamly.trade.controller;

import com.roamly.trade.service.ConsumerVoucherQueryService;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import com.roamly.trade.exception.BusinessException;
import com.roamly.trade.exception.GlobalExceptionHandler;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class ConsumerVoucherQueryControllerTest {
    @Test void validatesPositiveLongIdsAndHidesMissingVouchers() throws Exception {
        var service = mock(ConsumerVoucherQueryService.class);
        when(service.get(9L)).thenThrow(BusinessException.notFound("USER_VOUCHER_NOT_FOUND", "用户券不存在"));
        var mvc = MockMvcBuilders.standaloneSetup(new ConsumerVoucherQueryController(service))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
        for (String id : new String[]{"abc", "0", "-1", "9223372036854775808"})
            mvc.perform(get("/v1/users/me/vouchers/" + id)).andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("INVALID_ID"));
        mvc.perform(get("/v1/users/me/vouchers/9")).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("USER_VOUCHER_NOT_FOUND"));
        verify(service).get(9L); verifyNoMoreInteractions(service);
    }

    @Test void jakartaPaginationRejectsBeforeServiceAndDefaultsAreUnchanged() throws Exception {
        var service = mock(ConsumerVoucherQueryService.class);
        var mvc = MockMvcBuilders.standaloneSetup(new ConsumerVoucherQueryController(service))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
        for (String query : new String[]{"page=0", "size=0", "size=101", "page=abc"})
            mvc.perform(get("/v1/users/me/vouchers?" + query)).andExpect(status().isBadRequest());
        verifyNoInteractions(service);
        mvc.perform(get("/v1/users/me/vouchers")).andExpect(status().isOk());
        verify(service).list(null, 1, 10);
    }
}
