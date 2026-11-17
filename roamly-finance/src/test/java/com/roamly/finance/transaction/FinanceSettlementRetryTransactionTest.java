package com.roamly.finance.transaction;

import com.roamly.finance.exception.FinanceBusinessException;
import com.roamly.finance.repository.FinanceSettlementCommandRepository;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.baomidou.mybatisplus.core.incrementer.IdentifierGenerator;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DuplicateKeyException;

/** 固定结算重试状态机、幂等重放和跨批次键冲突。 */
class FinanceSettlementRetryTransactionTest {
    private final FinanceSettlementCommandRepository repository =
            mock(FinanceSettlementCommandRepository.class);
    private final IdentifierGenerator identifiers = mock(IdentifierGenerator.class);
    private final Clock clock = Clock.fixed(Instant.parse("2026-10-27T04:00:00Z"),
            ZoneId.of("Asia/Shanghai"));
    private final FinanceSettlementRetryTransaction transaction =
            new FinanceSettlementRetryTransaction(repository, identifiers, clock);

    @Test void createsWaitingAttemptAndRestartsFailedBatch() {
        when(repository.lockBatch(91L)).thenReturn(batch("FAILED"));
        when(repository.restartFailedBatch(91L, time())).thenReturn(1);
        when(identifiers.nextId(any())).thenReturn(101L);

        var result = transaction.prepare(91L, "retry-key-91");

        assertTrue(result.created());
        assertEquals(101L, result.attemptId());
        verify(repository).insertAttempt(101L, 91L, "retry-key-91", 870L, "SUCCESS");
    }

    @Test void sameKeyReplayReturnsOriginalAttemptEvenAfterBatchSucceeded() {
        when(repository.lockBatch(91L)).thenReturn(batch("SUCCEEDED"));
        when(repository.findAttemptByKey("retry-key-91")).thenReturn(attempt(91L));

        var result = transaction.prepare(91L, "retry-key-91");

        assertFalse(result.created());
        assertEquals(101L, result.attemptId());
        verify(repository, never()).restartFailedBatch(any(Long.class), any());
    }

    @Test void rejectsKeyReusedForAnotherBatch() {
        when(repository.lockBatch(91L)).thenReturn(batch("FAILED"));
        when(repository.findAttemptByKey("retry-key-91")).thenReturn(attempt(92L));

        var error = assertThrows(FinanceBusinessException.class,
                () -> transaction.prepare(91L, "retry-key-91"));

        assertEquals(409, error.status());
        assertEquals("IDEMPOTENCY_KEY_CONFLICT", error.code());
    }

    @Test void rejectsNewKeyForSucceededOrProcessingBatch() {
        when(repository.lockBatch(91L)).thenReturn(batch("SUCCEEDED"), batch("PROCESSING"));
        assertEquals("SETTLEMENT_ALREADY_SUCCEEDED", assertThrows(
                FinanceBusinessException.class,
                () -> transaction.prepare(91L, "retry-key-91")).code());
        assertEquals("SETTLEMENT_RETRY_IN_PROGRESS", assertThrows(
                FinanceBusinessException.class,
                () -> transaction.prepare(91L, "retry-key-92")).code());
    }

    @Test void databaseKeyRaceReplaysSameBatchBeforeChangingBatchState() {
        when(repository.lockBatch(91L)).thenReturn(batch("FAILED"));
        when(repository.findAttemptByKey("retry-key-91")).thenReturn(null);
        when(repository.lockAttemptByKey("retry-key-91")).thenReturn(attempt(91L));
        when(identifiers.nextId(any())).thenReturn(102L);
        when(repository.insertAttempt(102L, 91L, "retry-key-91", 870L, "SUCCESS"))
                .thenThrow(new DuplicateKeyException("idempotency race"));

        var result = transaction.prepare(91L, "retry-key-91");

        assertFalse(result.created());
        assertEquals(101L, result.attemptId());
        verify(repository, never()).restartFailedBatch(any(Long.class), any());
    }

    @Test void databaseKeyRaceRejectsCrossBatchWinnerWithoutChangingBatchState() {
        when(repository.lockBatch(91L)).thenReturn(batch("FAILED"));
        when(repository.findAttemptByKey("retry-key-91")).thenReturn(null);
        when(repository.lockAttemptByKey("retry-key-91")).thenReturn(attempt(92L));
        when(identifiers.nextId(any())).thenReturn(102L);
        when(repository.insertAttempt(102L, 91L, "retry-key-91", 870L, "SUCCESS"))
                .thenThrow(new DuplicateKeyException("idempotency race"));

        var error = assertThrows(FinanceBusinessException.class,
                () -> transaction.prepare(91L, "retry-key-91"));

        assertEquals("IDEMPOTENCY_KEY_CONFLICT", error.code());
        verify(repository, never()).restartFailedBatch(any(Long.class), any());
    }

    private FinanceSettlementCommandRepository.SettlementBatch batch(String status) {
        return new FinanceSettlementCommandRepository.SettlementBatch(91L, 7L,
                LocalDate.of(2026, 10, 27), status, 870L, 1);
    }
    private FinanceSettlementCommandRepository.ExecutionAttempt attempt(long batchId) {
        return new FinanceSettlementCommandRepository.ExecutionAttempt(101L, batchId,
                "retry-key-91", "SUCCESS", 870L, "SUCCESS", 1, null, null, false);
    }
    private LocalDateTime time() { return LocalDateTime.of(2026, 10, 27, 12, 0); }
}
