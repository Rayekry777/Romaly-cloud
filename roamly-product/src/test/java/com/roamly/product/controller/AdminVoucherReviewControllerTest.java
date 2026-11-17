package com.roamly.product.controller;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.roamly.product.exception.GlobalExceptionHandler;
import com.roamly.product.enums.VoucherReviewStatus;
import com.roamly.product.result.PageResult;
import com.roamly.product.service.AdminVoucherReviewService;
import java.util.List;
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

    @Test
    void validatesAndDelegatesReviewListAndDetail() throws Exception {
        when(service.list(VoucherReviewStatus.PENDING, null, "9", "券", 1, 20))
                .thenReturn(new PageResult<>(List.of(), 1, 20, 0));

        mvc.perform(get("/v1/admin/voucher-reviews")
                        .queryParam("status", "PENDING").queryParam("shopId", "9")
                        .queryParam("keyword", "券"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(0));
        verify(service).list(VoucherReviewStatus.PENDING, null, "9", "券", 1, 20);

        mvc.perform(get("/v1/admin/voucher-reviews/9007199254740993"))
                .andExpect(status().isOk());
        verify(service).get(9007199254740993L);

        mvc.perform(get("/v1/admin/voucher-reviews/not-a-number"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_ID"));
    }

    @Test
    void validatesAndDelegatesApprovalAndRejection() throws Exception {
        mvc.perform(post("/v1/admin/voucher-reviews/9007199254740993/approval")
                        .header("Idempotency-Key", "approval-key-0001")
                        .contentType("application/json").content("{\"version\":3}"))
                .andExpect(status().isOk());
        verify(service).approve(eq(9007199254740993L), eq("approval-key-0001"), any());

        mvc.perform(post("/v1/admin/voucher-reviews/31/rejection")
                        .header("Idempotency-Key", "rejection-key-001")
                        .contentType("application/json")
                        .content("{\"version\":3,\"reason\":\"资料不完整\"}"))
                .andExpect(status().isOk());
        verify(service).reject(eq(31L), eq("rejection-key-001"), any());

        mvc.perform(post("/v1/admin/voucher-reviews/31/rejection")
                        .header("Idempotency-Key", "rejection-key-002")
                        .contentType("application/json").content("{\"version\":3,\"reason\":\" \"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    }
}
