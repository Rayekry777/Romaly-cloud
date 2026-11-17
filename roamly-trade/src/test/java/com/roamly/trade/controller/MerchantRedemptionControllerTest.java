package com.roamly.trade.controller;

import com.roamly.trade.service.VoucherRedemptionConfirmationService;
import com.roamly.trade.service.VoucherRedemptionPreviewService;
import com.roamly.trade.service.VoucherRedemptionReversalService;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.roamly.trade.dto.VoucherRedemptionPreviewDTO;
import com.roamly.trade.dto.VoucherQrTokenPreviewDTO;
import com.roamly.trade.dto.VoucherRedemptionConfirmDTO;
import com.roamly.trade.dto.VoucherRedemptionReversalDTO;
import com.roamly.trade.exception.GlobalExceptionHandler;
import com.roamly.trade.vo.VoucherRedemptionPreviewVO;
import java.time.LocalDateTime;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.validation.beanvalidation.LocalValidatorFactoryBean;

class MerchantRedemptionControllerTest {
    private VoucherRedemptionPreviewService service;
    private VoucherRedemptionConfirmationService confirmations;
    private VoucherRedemptionReversalService reversals;
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        service = mock(VoucherRedemptionPreviewService.class);
        confirmations = mock(VoucherRedemptionConfirmationService.class);
        reversals = mock(VoucherRedemptionReversalService.class);
        var validator = new LocalValidatorFactoryBean();
        validator.afterPropertiesSet();
        mvc = MockMvcBuilders.standaloneSetup(
                        new MerchantRedemptionController(service, confirmations, reversals))
                .setValidator(validator).setControllerAdvice(new GlobalExceptionHandler()).build();
    }

    @Test
    void reversesOnMonolithPathAndRequiresReason() throws Exception {
        when(reversals.reverse(91L, "reverse-key-001",
                new VoucherRedemptionReversalDTO("顾客确认撤销"))).thenReturn(null);
        mvc.perform(post("/v1/merchant/redemptions/91/reversal")
                        .header("Idempotency-Key", "reverse-key-001")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"顾客确认撤销\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.code").value("OK"));

        mvc.perform(post("/v1/merchant/redemptions/91/reversal")
                        .header("Idempotency-Key", "reverse-key-001")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    }

    @Test
    void confirmsOnMonolithPathAndRequiresValidIdempotencyKey() throws Exception {
        when(confirmations.confirm("redeem-key-001", new VoucherRedemptionConfirmDTO("preview-token")))
                .thenReturn(null);
        mvc.perform(post("/v1/merchant/redemptions")
                        .header("Idempotency-Key", "redeem-key-001")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"previewToken\":\"preview-token\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.code").value("OK"));

    }

    @Test
    void keepsMonolithPathEnvelopeAndStringVoucherId() throws Exception {
        when(service.preview(new VoucherRedemptionPreviewDTO("123456789012"))).thenReturn(
                new VoucherRedemptionPreviewVO("preview-token", "81", "9012", "双人餐",
                        "CASH", "代金券", "面值 10.00 元", "购买后 30 天内有效", "不可叠加",
                        1, LocalDateTime.of(2026, 10, 25, 16, 35)));

        mvc.perform(post("/v1/merchant/redemptions/previews/by-code")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"123456789012\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("OK"))
                .andExpect(jsonPath("$.data.voucherId").value("81"))
                .andExpect(jsonPath("$.data.productTypeLabel").value("代金券"));
    }

    @Test
    void rejectsNonTwelveDigitCodeBeforeAuthorityCalls() throws Exception {
        mvc.perform(post("/v1/merchant/redemptions/previews/by-code")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"code\":\"123\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.fieldErrors[0].field").value("code"));
    }

    @Test
    void keepsMonolithQrPreviewPathAndValidatesToken() throws Exception {
        when(service.previewByQrToken(new VoucherQrTokenPreviewDTO("rq1.locator.signature")))
                .thenReturn(new VoucherRedemptionPreviewVO("preview-token", "81", "9012", "双人餐",
                        "CASH", "代金券", "面值 10.00 元", "购买后 30 天内有效", "不可叠加",
                        1, LocalDateTime.of(2026, 10, 25, 16, 35)));

        mvc.perform(post("/v1/merchant/redemptions/previews/by-qr-token")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"token\":\"rq1.locator.signature\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.previewToken").value("preview-token"));

        mvc.perform(post("/v1/merchant/redemptions/previews/by-qr-token")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"token\":\"\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    }
}
