package com.roamly.trade;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.ray.handler.GlobalExceptionHandler;
import com.ray.vo.VoucherOrderConfirmationVO;
import java.time.LocalDateTime;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class VoucherTradeControllerTest {
    private VoucherOrderConfirmationService service;
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        service = mock(VoucherOrderConfirmationService.class);
        mvc = MockMvcBuilders.standaloneSetup(new VoucherTradeController(service))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
    }

    @Test
    void returnsMonolithCompatibleEnvelopeAndStringIdentifiers() throws Exception {
        LocalDateTime now = LocalDateTime.of(2026, 10, 23, 16, 0);
        when(service.confirm(31L, 2)).thenReturn(new VoucherOrderConfirmationVO(
                "31", "10", "套餐", 500L, 2, 1, 3, 1000L,
                40L, 60L, 900L, 8, now, now.plusMinutes(15)));

        mvc.perform(post("/v1/voucher-products/31/order-confirmations")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"quantity\":2}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("OK"))
                .andExpect(jsonPath("$.message").value("操作成功"))
                .andExpect(jsonPath("$.data.productId").value("31"))
                .andExpect(jsonPath("$.data.shopId").value("10"))
                .andExpect(jsonPath("$.data.payAmount").value(900));
    }

    @Test
    void rejectsInvalidIdAndQuantityWithStableErrors() throws Exception {
        mvc.perform(post("/v1/voucher-products/not-a-number/order-confirmations")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"quantity\":1}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_ID"));

        mvc.perform(post("/v1/voucher-products/31/order-confirmations")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"quantity\":0}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.fieldErrors[0].field").value("quantity"));
    }
}
