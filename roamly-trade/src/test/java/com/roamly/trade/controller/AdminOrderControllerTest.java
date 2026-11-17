package com.roamly.trade.controller;

import com.roamly.trade.service.AdminOrderQueryService;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.roamly.trade.exception.GlobalExceptionHandler;
import com.roamly.trade.result.PageResult;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/** 固定原订单列表路径、分页信封及HTTP参数校验。 */
class AdminOrderControllerTest {
    @Test void returnsOriginalPageEnvelopeWithDefaults() throws Exception {
        var service = mock(AdminOrderQueryService.class);
        when(service.list(null, 1, 20)).thenReturn(new PageResult<>(List.of(), 1, 20, 0));
        var mvc = MockMvcBuilders.standaloneSetup(new AdminOrderController(service))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
        mvc.perform(get("/v1/admin/orders")).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.page").value(1))
                .andExpect(jsonPath("$.data.size").value(20))
                .andExpect(jsonPath("$.data.total").value(0))
                .andExpect(jsonPath("$.data.items").isEmpty());
    }

    @Test void invalidPaginationNeverReachesService() throws Exception {
        var service = mock(AdminOrderQueryService.class);
        var mvc = MockMvcBuilders.standaloneSetup(new AdminOrderController(service))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
        mvc.perform(get("/v1/admin/orders").param("page", "0"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        mvc.perform(get("/v1/admin/orders").param("size", "101"))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(service);
    }
}
