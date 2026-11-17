package com.roamly.trade.controller;

import com.roamly.trade.service.ConsumerOrderDetailService;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import com.roamly.trade.exception.BusinessException;
import com.roamly.trade.exception.GlobalExceptionHandler;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class ConsumerOrderDetailControllerTest {
    @Test void validatesIdsAndHidesMissingOrOtherConsumerOrders() throws Exception {
        var service = mock(ConsumerOrderDetailService.class);
        when(service.get(9L)).thenThrow(BusinessException.notFound("ORDER_NOT_FOUND", "订单不存在"));
        var mvc = MockMvcBuilders.standaloneSetup(new ConsumerOrderDetailController(service))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
        for (String id : new String[]{"abc", "0", "-1", "9223372036854775808"}) {
            mvc.perform(get("/v1/users/me/orders/" + id)).andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("INVALID_ID"));
        }
        mvc.perform(get("/v1/users/me/orders/9")).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("ORDER_NOT_FOUND"));
        verify(service).get(9L); verifyNoMoreInteractions(service);
    }
}
