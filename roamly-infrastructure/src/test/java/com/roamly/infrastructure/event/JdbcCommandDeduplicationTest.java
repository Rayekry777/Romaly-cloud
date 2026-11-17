package com.roamly.infrastructure.event;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.transaction.PlatformTransactionManager;

class JdbcCommandDeduplicationTest {
    private static final String FINGERPRINT = "a".repeat(64);

    @SuppressWarnings({"rawtypes", "unchecked"})
    @Test
    void returnsOnlyCompletedMatchingResponseAndRejectsFingerprintConflict() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        var commands = new JdbcCommandDeduplication(jdbc, mock(PlatformTransactionManager.class));
        when(jdbc.query(anyString(), any(RowMapper.class), eq("consumer"),
                eq("CONSUMER_REFUND_REQUEST"), eq("refund-key-001")))
                .thenReturn((List) List.of(new JdbcCommandDeduplication.CompletedRow(
                        FINGERPRINT, "{\"refundId\":\"91\"}", true)));

        assertEquals("91", commands.findCompleted("consumer", "CONSUMER_REFUND_REQUEST",
                "refund-key-001", FINGERPRINT).orElseThrow().path("refundId").asString());
        assertThrows(JdbcCommandDeduplication.FingerprintConflict.class,
                () -> commands.findCompleted("consumer", "CONSUMER_REFUND_REQUEST",
                        "refund-key-001", "b".repeat(64)));
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    @Test
    void incompleteCommandDoesNotProduceReplay() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        var commands = new JdbcCommandDeduplication(jdbc, mock(PlatformTransactionManager.class));
        when(jdbc.query(anyString(), any(RowMapper.class), any(), any(), any()))
                .thenReturn((List) List.of(new JdbcCommandDeduplication.CompletedRow(
                        FINGERPRINT, null, false)));

        assertEquals(java.util.Optional.empty(), commands.findCompleted(
                "consumer", "CONSUMER_REFUND_REQUEST", "refund-key-001", FINGERPRINT));
    }
}
