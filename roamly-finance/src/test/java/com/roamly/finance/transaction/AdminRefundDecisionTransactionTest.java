package com.roamly.finance.transaction;

import com.roamly.finance.channel.FinanceRefundGatewayResult;
import com.roamly.finance.channel.MockFinanceRefundGateway;
import com.roamly.finance.dto.FinanceRefundExecutionTask;
import com.roamly.finance.event.FinanceRefundEventStore;
import com.roamly.finance.exception.FinanceBusinessException;
import com.roamly.finance.repository.FinanceRefundRepository;
import com.roamly.finance.security.FinanceAuthorityGateway;
import com.roamly.finance.service.FinanceRefundExecutionLeaseService;
import com.roamly.finance.service.FinanceRefundExecutionWorker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.inOrder;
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
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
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
        var order = inOrder(repository, commands, authorities);
        order.verify(repository).lockRefundOrder(71L);
        order.verify(commands).execute(org.mockito.ArgumentMatchers.eq("admin"),
                org.mockito.ArgumentMatchers.eq("ADMIN_REFUND_DECISION"),
                org.mockito.ArgumentMatchers.eq("approve-key-001"), anyString(), any());
        order.verify(authorities).decideRefund(anyString(), any());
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

    @Test void failedRetryReusesOriginalAttemptAndNeverChangesChannelKey() {
        RootContext.bind("test-retry-xid");
        when(repository.lockRefund(91L)).thenReturn(failed());
        when(repository.lockExecutionAttempts(91L)).thenReturn(List.of(
                new FinanceRefundRepository.ExecutionAttempt(93L, 91L, "first-channel-key",
                        "MANUAL_REQUIRED", "SUCCESS", 300L, 3, null, null, false)));
        when(authorities.decideRefund(anyString(), any())).thenReturn(
                new RefundDecisionReceipt("91", "71", "APPROVED", "REFUNDING"));
        when(repository.approve(91L, 9L, 300L, null, 3, time())).thenReturn(1);
        when(repository.resetAttempt(93L, "SUCCESS")).thenReturn(1);

        transaction.decide(91L, 9L, true, null, "manual-retry-key", "request-91");

        verify(repository).resetAttempt(93L, "SUCCESS");
        verify(repository).resetFailedItems(91L, time());
        verify(repository, never()).insertAttempt(org.mockito.ArgumentMatchers.anyLong(),
                org.mockito.ArgumentMatchers.anyLong(), anyString(), org.mockito.ArgumentMatchers.anyLong(), any());
    }

    @Test void failedRetryCannotResetValidOldLease() {
        RootContext.bind("test-retry-xid");
        when(repository.lockRefund(91L)).thenReturn(failed());
        when(repository.lockExecutionAttempts(91L)).thenReturn(List.of(
                new FinanceRefundRepository.ExecutionAttempt(93L, 91L, "first-channel-key",
                        "PROCESSING", "SUCCESS", 300L, 3, "old-lease",
                        time().minusYears(1), true)));
        var error = org.junit.jupiter.api.Assertions.assertThrows(FinanceBusinessException.class,
                () -> transaction.decide(91L, 9L, true, null, "manual-retry-key", "request-91"));
        assertEquals("REFUND_EXECUTION_STATE_CONFLICT", error.code());
        verify(authorities, never()).decideRefund(anyString(), any());
    }

    @Test void failedRetryAllowsSingleExpiredProcessingAttempt() {
        RootContext.bind("test-retry-xid");
        when(repository.lockRefund(91L)).thenReturn(failed());
        when(repository.lockExecutionAttempts(91L)).thenReturn(List.of(
                new FinanceRefundRepository.ExecutionAttempt(93L, 91L, "first-channel-key",
                        "PROCESSING", "SUCCESS", 300L, 3, "expired-lease",
                        time().plusYears(1), false)));
        when(authorities.decideRefund(anyString(), any())).thenReturn(
                new RefundDecisionReceipt("91", "71", "APPROVED", "REFUNDING"));
        when(repository.approve(91L, 9L, 300L, null, 3, time())).thenReturn(1);
        when(repository.resetAttempt(93L, "SUCCESS")).thenReturn(1);

        transaction.decide(91L, 9L, true, null, "manual-retry-key", "request-91");

        verify(repository).resetAttempt(93L, "SUCCESS");
    }

    @Test void failedRetryReusesEarliestWhenAllHistoricalAttemptsAreTerminalFailures() {
        RootContext.bind("test-retry-xid");
        when(repository.lockRefund(91L)).thenReturn(failed());
        when(repository.lockExecutionAttempts(91L)).thenReturn(List.of(
                new FinanceRefundRepository.ExecutionAttempt(93L, 91L, "first-channel-key",
                        "MANUAL_REQUIRED", "ALWAYS_FAIL", 300L, 3, null, null, false),
                new FinanceRefundRepository.ExecutionAttempt(94L, 91L, "later-channel-key",
                        "FAILED", "ALWAYS_FAIL", 300L, 1, null, null, false)));
        when(authorities.decideRefund(anyString(), any())).thenReturn(
                new RefundDecisionReceipt("91", "71", "APPROVED", "REFUNDING"));
        when(repository.approve(91L, 9L, 300L, null, 3, time())).thenReturn(1);
        when(repository.resetAttempt(93L, "SUCCESS")).thenReturn(1);

        transaction.decide(91L, 9L, true, null, "manual-retry-key", "request-91");

        verify(repository).resetAttempt(93L, "SUCCESS");
        verify(repository, never()).resetAttempt(94L, "SUCCESS");
    }

    @Test void failedRetryRejectsMultipleAttemptsWhenAnyIsProcessing() {
        RootContext.bind("test-retry-xid");
        when(repository.lockRefund(91L)).thenReturn(failed());
        when(repository.lockExecutionAttempts(91L)).thenReturn(List.of(
                new FinanceRefundRepository.ExecutionAttempt(93L, 91L, "first-channel-key",
                        "MANUAL_REQUIRED", "SUCCESS", 300L, 3, null, null, false),
                new FinanceRefundRepository.ExecutionAttempt(94L, 91L, "later-channel-key",
                        "PROCESSING", "SUCCESS", 300L, 1, "expired",
                        time().minusYears(1), false)));

        var error = org.junit.jupiter.api.Assertions.assertThrows(FinanceBusinessException.class,
                () -> transaction.decide(91L, 9L, true, null,
                        "manual-retry-key", "request-91"));

        assertEquals("REFUND_EXECUTION_STATE_CONFLICT", error.code());
        verify(authorities, never()).decideRefund(anyString(), any());
    }

    @ParameterizedTest
    @ValueSource(strings = {"SUCCESS", "WAITING", "RETRY_WAITING", "UNKNOWN"})
    void failedRetryRejectsNonTerminalAttemptStates(String status) {
        RootContext.bind("test-retry-xid");
        when(repository.lockRefund(91L)).thenReturn(failed());
        when(repository.lockExecutionAttempts(91L)).thenReturn(List.of(
                new FinanceRefundRepository.ExecutionAttempt(93L, 91L, "first-channel-key",
                        status, "SUCCESS", 300L, 3, null, null, false)));

        var error = org.junit.jupiter.api.Assertions.assertThrows(FinanceBusinessException.class,
                () -> transaction.decide(91L, 9L, true, null,
                        "manual-retry-key", "request-91"));

        assertEquals("REFUND_EXECUTION_STATE_CONFLICT", error.code());
        verify(authorities, never()).decideRefund(anyString(), any());
    }

    @Test void failedRetryRefreshesMockScenarioThenSucceedsWithOriginalChannelKey() {
        RootContext.bind("test-retry-xid");
        var scenario = new java.util.concurrent.atomic.AtomicReference<>("ALWAYS_FAIL");
        when(repository.lockRefund(91L)).thenReturn(failed());
        when(repository.lockExecutionAttempts(91L)).thenReturn(List.of(
                new FinanceRefundRepository.ExecutionAttempt(93L, 91L, "first-channel-key",
                        "MANUAL_REQUIRED", scenario.get(), 300L, 3, null, null, false)));
        when(authorities.decideRefund(anyString(), any())).thenReturn(
                new RefundDecisionReceipt("91", "71", "APPROVED", "REFUNDING"));
        when(repository.approve(91L, 9L, 300L, null, 3, time())).thenReturn(1);
        when(repository.resetAttempt(93L, "SUCCESS")).thenAnswer(call -> {
            scenario.set(call.getArgument(1)); return 1;
        });
        transaction.decide(91L, 9L, true, null, "manual-retry-key", "request-91");

        var leases = mock(FinanceRefundExecutionLeaseService.class);
        var results = mock(FinanceRefundExecutionResultTransaction.class);
        var gateway = org.mockito.Mockito.spy(new MockFinanceRefundGateway("SUCCESS", 60_000));
        when(leases.claim(org.mockito.ArgumentMatchers.eq(93L), anyString())).thenReturn(
                new FinanceRefundExecutionTask(93L, "first-channel-key", 300L, 1, scenario.get()));
        when(results.apply(org.mockito.ArgumentMatchers.eq(93L), anyString(), any())).thenReturn(
                new FinanceRefundExecutionResultTransaction.Outcome(true, "test-retry-xid"));
        org.junit.jupiter.api.Assertions.assertTrue(
                new FinanceRefundExecutionWorker(leases, results, gateway, events).execute(93L, "same-node"));
        verify(gateway).refund("first-channel-key", 300L, 1, "SUCCESS");
        var result = org.mockito.ArgumentCaptor.forClass(FinanceRefundGatewayResult.class);
        verify(results).apply(org.mockito.ArgumentMatchers.eq(93L), anyString(), result.capture());
        assertEquals(FinanceRefundGatewayResult.Status.SUCCESS, result.getValue().status());
    }

    private FinanceRefundRepository.Refund failed() {
        return new FinanceRefundRepository.Refund(91L, 81L, 71L, 7L, 10L,
                300L, "FAILED", "OTHER", "说明", "双人餐", "MOCK", "CONSUMER",
                null, "FAILED", "failed", null, "MANUAL_APPROVED", "MANUAL_REQUIRED", null,
                time(), time(), 3, 9L, 9L, null, 3, time(), null, time());
    }

    private FinanceRefundRepository.Refund refund() {
        return new FinanceRefundRepository.Refund(91L, 81L, 71L, 7L, 10L,
                300L, "REQUESTED", "OTHER", "说明", "双人餐", "MOCK", "CONSUMER",
                null, null, null, null, "PENDING_REVIEW", "NOT_STARTED", null,
                null, null, 0, null, null, null, 3, time(), null, null);
    }
    private LocalDateTime time() { return LocalDateTime.of(2026, 10, 25, 12, 0); }
}
