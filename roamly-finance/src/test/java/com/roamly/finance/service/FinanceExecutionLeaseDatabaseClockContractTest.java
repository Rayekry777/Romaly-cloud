package com.roamly.finance.service;

import com.roamly.finance.repository.FinanceRefundRepository;
import com.roamly.finance.repository.FinanceSettlementCommandRepository;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

/** Mockito SQL契约测试；只固定数据库时钟SQL形态，不等同真实MySQL执行验证。 */
@SuppressWarnings("unchecked")
class FinanceExecutionLeaseDatabaseClockContractTest {
    private static final LocalDateTime RETRY_CLOCK =
            LocalDateTime.of(2026, 11, 5, 18, 30);

    @Test
    void refundClaimAndScanUseDatabaseClockWithoutChangingRetryClock() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        FinanceRefundRepository repository = new FinanceRefundRepository(jdbc);

        repository.claimAttempt(11L, "refund-worker", 30, RETRY_CLOCK);
        repository.findRunnableAttemptIds(0, 20, RETRY_CLOCK);

        verify(jdbc).update(argThat(sql -> normalized(sql).contains(
                        "LEASE_UNTIL=TIMESTAMPADD(SECOND,?,CURRENT_TIMESTAMP(6))")
                        && normalized(sql).contains(
                        "LEASE_UNTIL<=CURRENT_TIMESTAMP(6)")),
                eq("refund-worker"), eq(30), eq(RETRY_CLOCK), eq(11L), eq(RETRY_CLOCK));
        verify(jdbc).query(argThat(sql -> normalized(sql).contains("NEXT_RETRY_AT<=?")
                        && normalized(sql).contains(
                        "LEASE_UNTIL<=CURRENT_TIMESTAMP(6)")),
                any(org.springframework.jdbc.core.RowMapper.class), eq(RETRY_CLOCK), eq(20));
    }

    @Test
    void refundLockedAttemptAndManualResetUseDatabaseLeaseState() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.query(any(String.class),
                any(org.springframework.jdbc.core.RowMapper.class), any(Object[].class)))
                .thenReturn(List.of());
        FinanceRefundRepository repository = new FinanceRefundRepository(jdbc);

        repository.lockExecutionAttempt(11L);
        repository.resetAttempt(11L, "SUCCESS");

        verify(jdbc).query(argThat(sql -> normalized(sql).contains(
                        "LEASE_UNTIL>CURRENT_TIMESTAMP(6)ASLEASE_ACTIVE")
                        && normalized(sql).endsWith("FORUPDATE")),
                any(org.springframework.jdbc.core.RowMapper.class), eq(11L));
        verify(jdbc).update(argThat(sql -> normalized(sql).contains(
                        "STATUSIN('MANUAL_REQUIRED','FAILED')")
                        && normalized(sql).contains("STATUS='PROCESSING'ANDLEASE_UNTIL"
                        + "<=CURRENT_TIMESTAMP(6)")),
                eq("SUCCESS"), eq(11L));
    }

    @Test
    void settlementClaimScanAndLockedReadUseDatabaseClock() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.query(any(String.class),
                any(org.springframework.jdbc.core.RowMapper.class), any(Object[].class)))
                .thenReturn(List.of());
        FinanceSettlementCommandRepository repository =
                new FinanceSettlementCommandRepository(jdbc);

        repository.claimAttempt(21L, "settlement-worker", 30, RETRY_CLOCK);
        repository.findRunnableAttemptIds(20, RETRY_CLOCK);
        repository.findAttempt(21L, true);

        verify(jdbc).update(argThat(sql -> normalized(sql).contains(
                        "LEASE_UNTIL=TIMESTAMPADD(SECOND,?,CURRENT_TIMESTAMP(6))")
                        && normalized(sql).contains(
                        "LEASE_UNTIL<=CURRENT_TIMESTAMP(6)")),
                eq("settlement-worker"), eq(30), eq(RETRY_CLOCK), eq(21L), eq(RETRY_CLOCK));
        verify(jdbc).query(argThat(sql -> normalized(sql).contains("NEXT_RETRY_AT<=?")
                        && normalized(sql).contains(
                        "LEASE_UNTIL<=CURRENT_TIMESTAMP(6)")),
                any(org.springframework.jdbc.core.RowMapper.class), eq(RETRY_CLOCK), eq(20));
        verify(jdbc).query(argThat(sql -> normalized(sql).contains(
                        "LEASE_UNTIL>CURRENT_TIMESTAMP(6)ASLEASE_ACTIVE")
                        && normalized(sql).endsWith("FORUPDATE")),
                any(org.springframework.jdbc.core.RowMapper.class), eq(21L));
    }

    private static String normalized(String sql) {
        return sql.replaceAll("\\s+", "").toUpperCase(java.util.Locale.ROOT);
    }
}
