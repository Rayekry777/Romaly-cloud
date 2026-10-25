package com.roamly.finance;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.ray.dto.ConsumerRefundDTO;
import com.roamly.api.identity.ConsumerSummary;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 固定公开请求的身份校验时机、字符串ID和单体退款响应字段。 */
class FinanceRefundServiceTest {
    @Test
    void createsOrderRefundAndReturnsCurrentFinanceFact() {
        var authorities = mock(FinanceAuthorityGateway.class);
        var transaction = mock(FinanceRefundTransaction.class);
        var repository = mock(FinanceRefundRepository.class);
        var events = mock(FinanceRefundEventStore.class);
        when(authorities.requireConsumer()).thenReturn(new ConsumerSummary("7", "用户", null));
        when(authorities.requestId()).thenReturn("request-91");
        when(transaction.create(eq(7L), eq(71L), eq(List.of(81L)),
                eq("PLAN_CHANGED"), eq("行程变化"), eq("refund-key-001"),
                anyString(), eq("request-91"))).thenReturn(
                        new FinanceRefundTransaction.Outcome(91L, "xid-601"));
        var refund = new FinanceRefundRepository.Refund(91L, 81L, 71L, 7L, 10L,
                300L, "REQUESTED", "PLAN_CHANGED", "行程变化", "双人餐", "MOCK",
                "CONSUMER", null, null, null, null, "AUTO_APPROVED",
                "WAITING_EXECUTION", null, null, null, 0, null, null, null, 0,
                LocalDateTime.of(2026, 10, 25, 12, 0), null);
        when(repository.findRefund(91L)).thenReturn(refund);
        when(repository.findItems(91L)).thenReturn(List.of(new FinanceRefundRepository.Item(
                92L, 81L, false, 500L, 300L, 30L, 20L, 0L,
                300L, 0L, "PENDING", 0L, 0L)));
        var service = new FinanceRefundService(authorities, transaction, repository, events);

        var view = service.requestOrder(new ConsumerRefundDTO(71L, List.of(81L),
                "PLAN_CHANGED", "行程变化"), "refund-key-001");

        assertEquals("91", view.id());
        assertEquals("71", view.orderId());
        assertEquals("81", view.items().getFirst().voucherId());
        assertEquals("计划有变没时间消费", view.reason());
        verify(events).markGlobalCommitted("xid-601");
    }
}
