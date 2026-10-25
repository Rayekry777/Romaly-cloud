package com.roamly.trade;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.ray.handler.GlobalExceptionHandler;
import com.ray.vo.VoucherQrTokenVO;
import java.time.LocalDateTime;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class VoucherQrTokenControllerTest {
    private VoucherQrTokenService service;
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        service = mock(VoucherQrTokenService.class);
        mvc = MockMvcBuilders.standaloneSetup(new VoucherQrTokenController(service))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
    }

    @Test
    void keepsMonolithPathEnvelopeAndStringVoucherId() throws Exception {
        when(service.issue(81L)).thenReturn(new VoucherQrTokenVO(
                "rq1.locator.signature", LocalDateTime.of(2026, 10, 26, 0, 0)));

        mvc.perform(post("/v1/users/me/vouchers/81/qr-tokens"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("OK"))
                .andExpect(jsonPath("$.data.token").value("rq1.locator.signature"));

        mvc.perform(post("/v1/users/me/vouchers/not-a-number/qr-tokens"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_ID"));
    }
}
