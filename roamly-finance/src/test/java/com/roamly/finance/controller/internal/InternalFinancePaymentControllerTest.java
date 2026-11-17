package com.roamly.finance.controller.internal;

import com.roamly.finance.exception.FinanceExceptionHandler;
import com.roamly.finance.service.FinancePaymentCommandService;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.roamly.api.finance.PaymentCaptureCommand;
import com.roamly.api.finance.PaymentCaptureReceipt;
import java.time.LocalDateTime;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/** 固定内部支付控制器的字符串ID与校验错误契约。 */
class InternalFinancePaymentControllerTest {
    @Test
    void returnsAuthoritativeReceiptWithStringIds() throws Exception {
        FinancePaymentCommandService service = mock(FinancePaymentCommandService.class);
        when(service.capture(eq("roamly-trade"), eq("payment-key-101"), any()))
                .thenReturn(new PaymentCaptureReceipt("901", "31", "MOCK", "FAILED",
                        9900L, "模拟支付失败", LocalDateTime.of(2026, 10, 25, 10, 30, 15)));
        var mvc = MockMvcBuilders.standaloneSetup(new InternalFinancePaymentController(service))
                .setControllerAdvice(new FinanceExceptionHandler()).build();

        mvc.perform(post("/internal/v1/payments/captures")
                        .requestAttr("roamly.service.caller", "roamly-trade")
                        .header("Idempotency-Key", "payment-key-101")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"orderId":"31","userId":"7","shopId":"4","amount":9900,
                                 "provider":"MOCK","scenario":"MOCK_FAILURE",
                                 "occurredAt":"2026-10-25T10:30:15"}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.transactionId").value("901"))
                .andExpect(jsonPath("$.orderId").value("31"))
                .andExpect(jsonPath("$.status").value("FAILED"));
        verify(service).capture(eq("roamly-trade"), eq("payment-key-101"),
                any(PaymentCaptureCommand.class));
    }

    @Test
    void rejectsInvalidIdentifierBeforeServiceInvocation() throws Exception {
        FinancePaymentCommandService service = mock(FinancePaymentCommandService.class);
        var mvc = MockMvcBuilders.standaloneSetup(new InternalFinancePaymentController(service))
                .setControllerAdvice(new FinanceExceptionHandler()).build();

        mvc.perform(post("/internal/v1/payments/captures")
                        .requestAttr("roamly.service.caller", "roamly-trade")
                        .header("Idempotency-Key", "payment-key-102")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"orderId":"0","userId":"7","shopId":"4","amount":9900,
                                 "provider":"MOCK","scenario":"MOCK_FAILURE",
                                 "occurredAt":"2026-10-25T10:30:15"}
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    }
}
