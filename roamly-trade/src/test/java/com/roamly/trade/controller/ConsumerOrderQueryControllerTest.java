package com.roamly.trade.controller;

import com.roamly.trade.service.ConsumerOrderQueryService;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import com.roamly.trade.exception.GlobalExceptionHandler;
import com.roamly.trade.result.PageResult;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class ConsumerOrderQueryControllerTest {
    @Test void keepsDefaultTenItemPageAndValidatesLimits() throws Exception {
        var service = mock(ConsumerOrderQueryService.class);
        when(service.list(null, null, 1, 10)).thenReturn(new PageResult<>(List.of(), 1, 10, 0));
        var mvc = MockMvcBuilders.standaloneSetup(new ConsumerOrderQueryController(service))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
        mvc.perform(get("/v1/users/me/orders")).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.size").value(10));
        mvc.perform(get("/v1/users/me/orders").param("page", "0")).andExpect(status().isBadRequest());
        mvc.perform(get("/v1/users/me/orders").param("size", "101")).andExpect(status().isBadRequest());
        verify(service).list(null, null, 1, 10);
    }
}
