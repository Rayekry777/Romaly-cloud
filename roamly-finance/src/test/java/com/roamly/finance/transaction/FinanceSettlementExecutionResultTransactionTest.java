package com.roamly.finance.transaction;

import com.roamly.finance.channel.FinanceSettlementGatewayResult;
import com.roamly.finance.event.FinanceSettlementEventStore;
import com.roamly.finance.repository.FinanceSettlementCommandRepository;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import org.junit.jupiter.api.Test;

/** 固定有效租约栅栏、成功和失败终态的原子回写。 */
class FinanceSettlementExecutionResultTransactionTest {
    private final FinanceSettlementCommandRepository repository =
            mock(FinanceSettlementCommandRepository.class);
    private final FinanceSettlementEventStore events = mock(FinanceSettlementEventStore.class);
    private final Clock clock = Clock.fixed(Instant.parse("2026-10-27T04:00:00Z"),
            ZoneId.of("Asia/Shanghai"));
    private final FinanceSettlementExecutionResultTransaction transaction =
            new FinanceSettlementExecutionResultTransaction(repository, events, clock);

    @Test void expiredLeaseCannotWriteBack() {
        when(repository.findAttempt(101L, true)).thenReturn(attempt(false));
        assertFalse(transaction.apply(101L, "worker-a", success()));
        verify(repository, never()).lockBatch(91L);
    }

    @Test void successCompletesAttemptBatchAndOutbox() {
        when(repository.findAttempt(101L, true)).thenReturn(attempt(true));
        when(repository.lockBatch(91L)).thenReturn(batch());
        when(repository.completeAttempt(101L, "MOCK-91", time())).thenReturn(1);
        when(repository.completeBatch(91L, time())).thenReturn(1);

        assertTrue(transaction.apply(101L, "worker-a", success()));

        verify(events).appendResult(batch(), "SUCCEEDED", null, time());
    }

    @Test void failureRecordsTerminalBatchForLaterExplicitRetry() {
        when(repository.findAttempt(101L, true)).thenReturn(attempt(true));
        when(repository.lockBatch(91L)).thenReturn(batch());
        when(repository.failAttempt(101L, "failed", time())).thenReturn(1);
        when(repository.failBatch(91L, "failed", time())).thenReturn(1);
        var failure = new FinanceSettlementGatewayResult(
                FinanceSettlementGatewayResult.Status.RETRYABLE_FAILURE, null, "failed");

        assertTrue(transaction.apply(101L, "worker-a", failure));

        verify(events).appendResult(batch(), "FAILED", "failed", time());
    }

    private FinanceSettlementCommandRepository.ExecutionAttempt attempt(boolean leaseActive) {
        return new FinanceSettlementCommandRepository.ExecutionAttempt(101L, 91L,
                "settlement:7:2026-10-27", "PROCESSING", 870, "SUCCESS", 1,
                "worker-a", time().minusYears(1), leaseActive);
    }
    private FinanceSettlementCommandRepository.SettlementBatch batch() {
        return new FinanceSettlementCommandRepository.SettlementBatch(91L, 7L,
                LocalDate.of(2026, 10, 27), "PROCESSING", 870, 0);
    }
    private FinanceSettlementGatewayResult success() {
        return new FinanceSettlementGatewayResult(
                FinanceSettlementGatewayResult.Status.SUCCESS, "MOCK-91", null);
    }
    private LocalDateTime time() { return LocalDateTime.of(2026, 10, 27, 12, 0); }
}
