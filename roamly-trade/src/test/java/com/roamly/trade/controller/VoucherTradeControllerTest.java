package com.roamly.trade.controller;

import com.roamly.trade.service.VoucherOrderConfirmationService;
import com.roamly.trade.service.VoucherOrderService;
import com.roamly.trade.service.VoucherPaymentService;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.roamly.trade.exception.GlobalExceptionHandler;
import com.roamly.trade.vo.VoucherOrderConfirmationVO;
import com.roamly.trade.vo.VoucherOrderVO;
import com.roamly.trade.dto.VoucherPaymentDTO;
import java.time.LocalDateTime;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class VoucherTradeControllerTest {
    private VoucherOrderConfirmationService service;
    private VoucherOrderService orders;
    private VoucherPaymentService payments;
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        service = mock(VoucherOrderConfirmationService.class);
        orders = mock(VoucherOrderService.class);
        payments = mock(VoucherPaymentService.class);
        mvc = MockMvcBuilders.standaloneSetup(new VoucherTradeController(service, orders, payments))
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

    @Test
    void createsOrderWithRequiredIdempotencyKeyAndStringIdentifiers() throws Exception {
        LocalDateTime now = LocalDateTime.of(2026, 10, 23, 16, 0);
        when(orders.create(31L, 2, "order-key-51")).thenReturn(new VoucherOrderVO(
                "9001", "9001", "7", "10", "31", "套餐", 2, 500L, 1000L,
                40L, 60L, 900L, "PENDING_PAYMENT", now, null, null, now.plusMinutes(15),
                "/v1/voucher-products/31/media/61/content", "CASH", "代金券",
                "ROAMLY", "DIRECT", null, null, null));

        mvc.perform(post("/v1/voucher-products/31/orders")
                        .header("Idempotency-Key", "order-key-51")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"quantity\":2}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.id").value("9001"))
                .andExpect(jsonPath("$.data.productId").value("31"))
                .andExpect(jsonPath("$.data.payAmount").value(900));

        mvc.perform(post("/v1/voucher-products/31/orders")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"quantity\":2}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_PARAMETER"));
    }

    @Test
    void preparesPaymentWithMonolithPathAndStringOrderId() throws Exception {
        LocalDateTime expires = LocalDateTime.of(2026, 10, 23, 16, 15);
        when(payments.prepare(9001L)).thenReturn(new com.roamly.trade.vo.VoucherPaymentVO(
                "MOCK", true, "", null, null, "9001", "PENDING", 900L, null, expires));

        mvc.perform(post("/v1/users/me/orders/9001/payments/prepare"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.paymentMode").value("MOCK"))
                .andExpect(jsonPath("$.data.paymentAvailable").value(true))
                .andExpect(jsonPath("$.data.orderId").value("9001"))
                .andExpect(jsonPath("$.data.amount").value(900));

        mvc.perform(post("/v1/users/me/orders/not-a-number/payments/prepare"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_ID"));
    }

    @Test
    void paysWithMonolithPathBodyAndRequiredIdempotencyKey() throws Exception {
        LocalDateTime paid = LocalDateTime.of(2026, 10, 25, 10, 30, 15);
        LocalDateTime expires = LocalDateTime.of(2026, 10, 25, 10, 45);
        when(payments.pay(9001L, new VoucherPaymentDTO("MOCK_SUCCESS"), "payment-key-51"))
                .thenReturn(new com.roamly.trade.vo.VoucherPaymentVO("MOCK", true, "", null,
                        "8001", "9001", "SUCCEEDED", 900L, paid, expires));

        mvc.perform(post("/v1/users/me/orders/9001/payments")
                        .header("Idempotency-Key", "payment-key-51")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"scenario\":\"MOCK_SUCCESS\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.transactionId").value("8001"))
                .andExpect(jsonPath("$.data.orderId").value("9001"))
                .andExpect(jsonPath("$.data.status").value("SUCCEEDED"));

        mvc.perform(post("/v1/users/me/orders/9001/payments")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"scenario\":\"MOCK_SUCCESS\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_PARAMETER"));
    }
}
