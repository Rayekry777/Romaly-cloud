package com.roamly.finance.controller;

import com.roamly.finance.exception.FinanceExceptionHandler;
import com.roamly.finance.service.FinanceRefundService;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.roamly.finance.dto.ConsumerRefundDTO;
import com.roamly.finance.dto.VoucherRefundDTO;
import com.roamly.finance.result.PageResult;
import com.roamly.finance.vo.RefundTimelineEventVO;
import com.roamly.finance.vo.VoucherRefundVO;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.validation.beanvalidation.LocalValidatorFactoryBean;

/** 固定两个原公开路径、成功信封及400参数边界。 */
class VoucherRefundControllerTest {
    @Test
    void keepsSingleAndOrderRequestContracts() throws Exception {
        FinanceRefundService service = mock(FinanceRefundService.class);
        when(service.requestSingle(eq(81L), any(VoucherRefundDTO.class),
                eq("refund-key-001"))).thenReturn(view());
        when(service.requestOrder(any(ConsumerRefundDTO.class),
                eq("refund-key-002"))).thenReturn(view());
        var validator = new LocalValidatorFactoryBean();
        validator.afterPropertiesSet();
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new VoucherRefundController(service))
                .setValidator(validator).setControllerAdvice(new FinanceExceptionHandler()).build();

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

    @Test
    void keepsConsumerListDetailAndTimelineContracts() throws Exception {
        FinanceRefundService service = mock(FinanceRefundService.class);
        when(service.list("requested", 1, 20))
                .thenReturn(new PageResult<>(List.of(view()), 1, 20, 1));
        when(service.get(91L)).thenReturn(view());
        when(service.timeline(91L)).thenReturn(List.of(new RefundTimelineEventVO(
                "APPLICATION_CREATED", "已提交退款申请", "AUTO_APPROVED", "行程变化",
                LocalDateTime.of(2026, 10, 25, 12, 0))));
        var validator = new LocalValidatorFactoryBean();
        validator.afterPropertiesSet();
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new VoucherRefundController(service))
                .setValidator(validator).setControllerAdvice(new FinanceExceptionHandler()).build();

        mvc.perform(get("/v1/users/me/refunds").param("status", "requested"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].id").value("91"))
                .andExpect(jsonPath("$.data.page").value(1))
                .andExpect(jsonPath("$.data.size").value(20))
                .andExpect(jsonPath("$.data.total").value(1));

        mvc.perform(get("/v1/users/me/refunds/91"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.orderId").value("71"));

        mvc.perform(get("/v1/users/me/refunds/91/timeline"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].type").value("APPLICATION_CREATED"));

        mvc.perform(get("/v1/users/me/refunds/9999999999999999999"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_ID"));
        mvc.perform(get("/v1/users/me/refunds/not-a-number/timeline"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_ID"));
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
