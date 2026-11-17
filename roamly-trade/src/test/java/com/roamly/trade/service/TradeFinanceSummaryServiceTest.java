package com.roamly.trade.service;

import com.roamly.trade.repository.TradeRedemptionRepository;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.LocalDate;
import java.time.LocalDateTime;
import org.junit.jupiter.api.Test;

/** 固定trade自然日核销汇总边界及字段映射。 */
class TradeFinanceSummaryServiceTest {
    @Test
    void usesClosedOpenDayAndReturnsAuthoritativeAmounts() {
        TradeRedemptionRepository repository = mock(TradeRedemptionRepository.class);
        LocalDate date = LocalDate.of(2026, 10, 27);
        when(repository.summarizeSuccessful(31L, date.atStartOfDay(),
                date.plusDays(1).atStartOfDay())).thenReturn(
                new TradeRedemptionRepository.DailySummary(
                        2, 3, 1200, 100, 80, 900, 55, 1025));

        var result = new TradeFinanceSummaryService(repository).daily(31L, date);

        assertEquals(2L, result.redeemedVoucherCount());
        assertEquals(3L, result.redemptionCount());
        assertEquals(80L, result.platformSubsidyAmount());
        assertEquals(1025L, result.estimatedIncomeAmount());
        verify(repository).summarizeSuccessful(31L,
                LocalDateTime.of(2026, 10, 27, 0, 0),
                LocalDateTime.of(2026, 10, 28, 0, 0));
    }
}
