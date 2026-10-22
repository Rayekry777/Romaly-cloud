package com.ray.controller;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.ray.handler.GlobalExceptionHandler;
import com.ray.service.AdminVoucherReviewService;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class AdminVoucherReviewControllerTest {
    private final AdminVoucherReviewService service = mock(AdminVoucherReviewService.class);
    private final MockMvc mvc = MockMvcBuilders.standaloneSetup(new AdminVoucherReviewController(service))
            .setControllerAdvice(new GlobalExceptionHandler()).build();

    @Test
    void validatesAndDelegatesPlatformSubsidyUpdate() throws Exception {
        mvc.perform(put("/v1/admin/voucher-reviews/9007199254740993/platform-subsidy")
                        .contentType("application/json")
                        .content("{\"version\":3,\"platformDiscountAmount\":500}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("OK"))
                .andExpect(jsonPath("$.data").doesNotExist());
        verify(service).updatePlatformSubsidy(eq(9007199254740993L), any());

        mvc.perform(put("/v1/admin/voucher-reviews/31/platform-subsidy")
                        .contentType("application/json")
                        .content("{\"version\":3,\"platformDiscountAmount\":100000001}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        mvc.perform(put("/v1/admin/voucher-reviews/not-a-number/platform-subsidy")
                        .contentType("application/json")
                        .content("{\"version\":3,\"platformDiscountAmount\":0}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_ID"));
    }
}
