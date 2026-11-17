package com.roamly.trade.controller;

import com.roamly.trade.service.ConsumerOrderCancelService;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import com.roamly.trade.exception.BusinessException;
import com.roamly.trade.exception.GlobalExceptionHandler;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class ConsumerOrderCancelControllerTest {
    @Test void returnsEmpty204WithoutPublicIdempotencyKeyAndPreservesErrors() throws Exception {
        var service = mock(ConsumerOrderCancelService.class);
        doThrow(BusinessException.conflict("ORDER_STATUS_CONFLICT", "已变化")).when(service).cancel(2L);
        var mvc = MockMvcBuilders.standaloneSetup(new ConsumerOrderCancelController(service))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
        mvc.perform(delete("/v1/users/me/orders/1")).andExpect(status().isNoContent()).andExpect(content().string(""));
        mvc.perform(delete("/v1/users/me/orders/abc")).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_ID"));
        mvc.perform(delete("/v1/users/me/orders/2")).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("ORDER_STATUS_CONFLICT"));
        verify(service).cancel(1L); verify(service).cancel(2L); verifyNoMoreInteractions(service);
    }
}
