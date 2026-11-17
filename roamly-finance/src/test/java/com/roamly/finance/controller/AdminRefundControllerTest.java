package com.roamly.finance.controller;

import com.roamly.finance.exception.FinanceExceptionHandler;
import com.roamly.finance.service.FinanceRefundService;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.roamly.finance.result.PageResult;
import com.roamly.finance.vo.RefundTimelineEventVO;
import com.roamly.finance.vo.VoucherRefundVO;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.validation.beanvalidation.LocalValidatorFactoryBean;

/** 固定管理端退款列表、详情、时间线和字符串ID公开契约。 */
class AdminRefundControllerTest {
    @Test
    void exposesAdminRefundReadContracts() throws Exception {
        FinanceRefundService service = mock(FinanceRefundService.class);
        when(service.listAdmin("failed", "PROCESSING", 1, 20))
                .thenReturn(new PageResult<>(List.of(view()), 1, 20, 1));
        when(service.getAdmin(91L)).thenReturn(view());
        when(service.timelineAdmin(91L)).thenReturn(List.of(new RefundTimelineEventVO(
                "APPLICATION_CREATED", "已提交退款申请", "AUTO_APPROVED", "行程变化",
                LocalDateTime.of(2026, 10, 25, 12, 0))));
        when(service.decideAdmin(91L, true, null, "approve-key-001")).thenReturn(view());
        when(service.decideAdmin(91L, false, "凭证不足", "reject-key-001")).thenReturn(view());
        var validator = new LocalValidatorFactoryBean();
        validator.afterPropertiesSet();
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new AdminRefundController(service))
                .setValidator(validator).setControllerAdvice(new FinanceExceptionHandler()).build();

        mvc.perform(get("/v1/admin/refunds").param("status", "failed")
                        .param("queue", "PROCESSING"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].id").value("91"))
                .andExpect(jsonPath("$.data.total").value(1));
        mvc.perform(get("/v1/admin/refunds/91"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.orderId").value("71"));
        mvc.perform(get("/v1/admin/refunds/91/timeline"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].type").value("APPLICATION_CREATED"));
        mvc.perform(get("/v1/admin/refunds/9999999999999999999"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_ID"));
        mvc.perform(get("/v1/admin/refunds/not-a-number/timeline"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_ID"));
        mvc.perform(post("/v1/admin/refunds/91/approval")
                        .header("Idempotency-Key", "approve-key-001"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.id").value("91"));
        mvc.perform(post("/v1/admin/refunds/91/rejection")
                        .header("Idempotency-Key", "reject-key-001")
                        .param("reason", "凭证不足"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.id").value("91"));
    }

    private VoucherRefundVO view() {
        return new VoucherRefundVO("91", "81", "71", 300L, "FAILED",
                "PLAN_CHANGED", "计划有变没时间消费", "行程变化", "双人餐", "MOCK",
                "91", "71", LocalDateTime.of(2026, 10, 25, 12, 0), null,
                "CONSUMER", null, null, null, null, "MANUAL_APPROVED",
                "FAILED", "渠道超时", null, null, 1, "9", "9",
                "凭证通过", 2, List.of());
    }
}
