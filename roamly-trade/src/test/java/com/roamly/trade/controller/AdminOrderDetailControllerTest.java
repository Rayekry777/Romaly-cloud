package com.roamly.trade.controller;

import com.roamly.trade.service.AdminOrderDetailService;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import com.roamly.trade.exception.BusinessException;
import com.roamly.trade.exception.GlobalExceptionHandler;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class AdminOrderDetailControllerTest {
    @Test void rejectsInvalidIdAndPreservesMissingOrderError() throws Exception {
        var service = mock(AdminOrderDetailService.class);
        when(service.get(9L)).thenThrow(BusinessException.notFound("ORDER_NOT_FOUND", "订单不存在"));
        var mvc = MockMvcBuilders.standaloneSetup(new AdminOrderDetailController(service))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
        mvc.perform(get("/v1/admin/orders/abc")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_ID"));
        mvc.perform(get("/v1/admin/orders/9")).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("ORDER_NOT_FOUND"));
        verify(service, never()).get(null);
    }
}
