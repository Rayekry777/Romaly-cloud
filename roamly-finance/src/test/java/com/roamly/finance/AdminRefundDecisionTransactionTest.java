package com.roamly.finance;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.baomidou.mybatisplus.core.incrementer.IdentifierGenerator;
import com.roamly.api.trade.RefundDecisionReceipt;
import com.roamly.infrastructure.event.JdbcCommandDeduplication;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.function.Supplier;
import org.apache.seata.core.context.RootContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 固定人工审核在一个全局分支内同步trade、finance、执行尝试和Outbox。 */
class AdminRefundDecisionTransactionTest {
    private final FinanceAuthorityGateway authorities = mock(FinanceAuthorityGateway.class);
    private final FinanceRefundRepository repository = mock(FinanceRefundRepository.class);
    private final FinanceRefundEventStore events = mock(FinanceRefundEventStore.class);
    private final JdbcCommandDeduplication commands = mock(JdbcCommandDeduplication.class);
    private final IdentifierGenerator identifiers = mock(IdentifierGenerator.class);
    private AdminRefundDecisionTransaction transaction;

    @SuppressWarnings("unchecked")
    @BeforeEach void setUp() {
        transaction = new AdminRefundDecisionTransaction(authorities, repository, events,
                commands, identifiers, JsonMapper.builder().build(),
                Clock.fixed(Instant.parse("2026-10-25T04:00:00Z"),
                        ZoneId.of("Asia/Shanghai")), "SUCCESS");
        when(commands.execute(anyString(), anyString(), anyString(), anyString(), any()))
                .thenAnswer(invocation -> ((Supplier<JsonNode>) invocation.getArgument(4)).get());
        when(repository.findRefund(91L)).thenReturn(refund());
        when(repository.lockRefund(91L)).thenReturn(refund());
        when(repository.findItems(91L)).thenReturn(List.of(
                new FinanceRefundRepository.Item(92L, 81L, false, 500L, 300L,
                        30L, 20L, 0L, 300L, 0L, "PENDING", 0L, 0L)));
    }

    @AfterEach void clearXid() {
        if (RootContext.getXID() != null) RootContext.unbind();
    }

    @Test void approvalCreatesOneAttemptAndCommittedEvents() {
        RootContext.bind("192.168.126.129:8091:801");
        when(authorities.decideRefund(anyString(), any())).thenReturn(
                new RefundDecisionReceipt("91", "71", "APPROVED", "REFUNDING"));
        when(repository.approve(91L, 9L, 300L, null, 3, time())).thenReturn(1);
        when(identifiers.nextId(any())).thenReturn(93L);
        when(repository.insertAttempt(93L, 91L, "approve-key-001:execute", 300L, "SUCCESS"))
                .thenReturn(1);

        var outcome = transaction.decide(91L, 9L, true, null,
                "approve-key-001", "request-91");

        assertEquals(91L, outcome.refundId());
        verify(repository).insertAttempt(93L, 91L, "approve-key-001:execute", 300L, "SUCCESS");
        verify(events).appendDecision(refund(), 9L, true, null, "request-91",
                "192.168.126.129:8091:801", time());
    }

    @Test void rejectionFailsItemsAndDoesNotCreateExecutionAttempt() {
        RootContext.bind("192.168.126.129:8091:802");
        when(authorities.decideRefund(anyString(), any())).thenReturn(
                new RefundDecisionReceipt("91", "71", "REJECTED", "REJECTED"));
        when(repository.reject(91L, 9L, "凭证不足", 3, time())).thenReturn(1);

        transaction.decide(91L, 9L, false, "凭证不足",
                "reject-key-001", "request-92");

        verify(repository).failPendingItems(91L, time());
        verify(repository, never()).insertAttempt(any(Long.class), any(Long.class),
                anyString(), any(Long.class), anyString());
    }

    @Test void existingAttemptKeepsCurrentFactWithoutCallingTrade() {
        RootContext.bind("192.168.126.129:8091:803");
        when(repository.hasAttempt(91L)).thenReturn(true);

        var outcome = transaction.decide(91L, 9L, true, null,
                "approve-key-002", "request-93");

        assertFalse(outcome.changed());
        verify(authorities, never()).decideRefund(anyString(), any());
    }

    private FinanceRefundRepository.Refund refund() {
        return new FinanceRefundRepository.Refund(91L, 81L, 71L, 7L, 10L,
                300L, "REQUESTED", "OTHER", "说明", "双人餐", "MOCK", "CONSUMER",
                null, null, null, null, "PENDING_REVIEW", "NOT_STARTED", null,
                null, null, 0, null, null, null, 3, time(), null, null);
    }
    private LocalDateTime time() { return LocalDateTime.of(2026, 10, 25, 12, 0); }
}
