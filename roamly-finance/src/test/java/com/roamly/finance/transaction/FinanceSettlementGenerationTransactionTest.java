package com.roamly.finance.transaction;

import com.roamly.finance.repository.FinanceSettlementCommandRepository;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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
import java.util.List;
import org.junit.jupiter.api.Test;

/** 固定前一自然日、历史复用、金额方向和批次快照。 */
class FinanceSettlementGenerationTransactionTest {
    private final FinanceSettlementCommandRepository repository =
            mock(FinanceSettlementCommandRepository.class);
    private final IdentifierGenerator identifiers = mock(IdentifierGenerator.class);
    private final Clock clock = Clock.fixed(Instant.parse("2026-10-27T04:00:00Z"),
            ZoneId.of("Asia/Shanghai"));
    private final FinanceSettlementGenerationTransaction transaction =
            new FinanceSettlementGenerationTransaction(repository, identifiers, clock, "SUCCESS");

    @Test void reusesExistingHistoricalBatchWithoutReadingLedger() {
        when(repository.findByShopAndDate(7L, date())).thenReturn(
                new FinanceSettlementCommandRepository.SettlementBatch(
                        91L, 7L, date(), "SUCCEEDED", 800, 1));

        var result = transaction.generate(7L, date());

        assertEquals(91L, result.batchId());
        assertFalse(result.created());
        verify(repository, never()).lockEligibleEntries(any(Long.class), any(), any());
    }

    @Test void doesNotCreateEmptyBatch() {
        var result = transaction.generate(7L, date());
        assertEquals(0L, result.batchId());
        verify(repository).lockEligibleEntries(7L,
                LocalDateTime.of(2026, 10, 26, 0, 0),
                LocalDateTime.of(2026, 10, 27, 0, 0));
        verify(repository, never()).insertBatch(any(Long.class), any(Long.class), any(),
                any(Long.class), any());
    }

    @Test void createsImmutableItemsWithMonolithEquivalentAmountDirection() {
        var entries = List.of(
                entry(11, "REDEMPTION_RECOGNIZED", "CREDIT", 1000),
                entry(12, "SERVICE_FEE_RECOGNIZED", "CREDIT", 100),
                entry(13, "SERVICE_FEE_REFUNDED", "CREDIT", 20),
                entry(14, "SETTLEMENT_ADJUSTMENT", "DEBIT", 50));
        when(repository.lockEligibleEntries(any(Long.class), any(), any())).thenReturn(entries);
        when(identifiers.nextId(any())).thenReturn(91L, 101L, 102L, 103L, 104L, 201L);

        var result = transaction.generate(7L, date());

        assertTrue(result.created());
        assertEquals(91L, result.batchId());
        verify(repository).insertBatch(91L, 7L, date(), 870L,
                LocalDateTime.of(2026, 10, 27, 12, 0));
        verify(repository).insertItem(101L, 91L, 11L, 1000L);
        verify(repository).insertItem(102L, 91L, 12L, -100L);
        verify(repository).insertItem(103L, 91L, 13L, 20L);
        verify(repository).insertItem(104L, 91L, 14L, -50L);
        verify(repository).insertAttempt(201L, 91L, "settlement:7:2026-10-27",
                870L, "SUCCESS");
    }

    private FinanceSettlementCommandRepository.LedgerEntry entry(long id, String type,
            String side, long amount) {
        return new FinanceSettlementCommandRepository.LedgerEntry(id, type, side, amount);
    }
    private LocalDate date() { return LocalDate.of(2026, 10, 27); }
}
