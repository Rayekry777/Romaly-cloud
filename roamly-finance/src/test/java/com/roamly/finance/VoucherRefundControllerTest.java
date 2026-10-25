package com.roamly.finance;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.ray.dto.ConsumerRefundDTO;
import com.ray.dto.VoucherRefundDTO;
import com.ray.vo.VoucherRefundVO;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/** 固定两个原公开路径、成功信封及400参数边界。 */
class VoucherRefundControllerTest {
    @Test
    void keepsSingleAndOrderRequestContracts() throws Exception {
        FinanceRefundService service = mock(FinanceRefundService.class);
        when(service.requestSingle(eq(81L), any(VoucherRefundDTO.class),
                eq("refund-key-001"))).thenReturn(view());
        when(service.requestOrder(any(ConsumerRefundDTO.class),
                eq("refund-key-002"))).thenReturn(view());
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new VoucherRefundController(service))
                .setControllerAdvice(new FinanceExceptionHandler()).build();

        mvc.perform(post("/v1/users/me/vouchers/81/refunds")
                .header("Idempotency-Key", "refund-key-001")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"reasonCode":"PLAN_CHANGED","description":"行程变化","quantity":1}
                        """))
                .andExpect(status().isOk()).andExpect(jsonPath("$.code").value("OK"))
                .andExpect(jsonPath("$.data.id").value("91"));

        mvc.perform(post("/v1/users/me/refunds")
                .header("Idempotency-Key", "refund-key-002")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"orderId":71,"voucherIds":[81],"reasonCode":"PLAN_CHANGED",
                         "description":"行程变化"}
                        """))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.orderId").value("71"));

        mvc.perform(post("/v1/users/me/vouchers/81/refunds")
                .header("Idempotency-Key", "refund-key-001")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"reasonCode":"PLAN_CHANGED","quantity":2}
                        """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));

        mvc.perform(post("/v1/users/me/refunds")
                .header("Idempotency-Key", "refund-key-003")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"orderId":-71,"voucherIds":[81],"reasonCode":"PLAN_CHANGED"}
                        """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));

        mvc.perform(post("/v1/users/me/refunds")
                .header("Idempotency-Key", "refund-key-004")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"orderId":71,"voucherIds":[81],"reasonCode":"FREE_TEXT"}
                        """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    }

    private VoucherRefundVO view() {
        return new VoucherRefundVO("91", "81", "71", 300L, "REQUESTED",
                "PLAN_CHANGED", "计划有变没时间消费", "行程变化", "双人餐", "MOCK",
                "91", "71", LocalDateTime.of(2026, 10, 25, 12, 0), null,
                "CONSUMER", null, null, null, null, "AUTO_APPROVED",
                "WAITING_EXECUTION", null, null, null, 0, null, null,
                null, 0, List.of());
    }
}
