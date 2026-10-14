package com.roamly.infrastructure.event;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;

class SeataOutboxOutcomeRecoveryTest {
    @Test
    void finiteBatchCountsEveryFailClosedResolution() {
        JdbcOutbox outbox = mock(JdbcOutbox.class);
        SeataOutboxOutcomeCoordinator coordinator = mock(SeataOutboxOutcomeCoordinator.class);
        when(outbox.findUnresolvedGlobalXids(Duration.ofSeconds(5), 10))
                .thenReturn(List.of("commit", "rollback", "held", "raced"));
        when(coordinator.reconcile("commit")).thenReturn(result(SeataGlobalOutcomeResolver.Resolution.COMMITTED));
        when(coordinator.reconcile("rollback")).thenReturn(result(SeataGlobalOutcomeResolver.Resolution.ROLLED_BACK));
        when(coordinator.reconcile("held")).thenReturn(result(SeataGlobalOutcomeResolver.Resolution.HELD));
        when(coordinator.reconcile("raced")).thenReturn(result(SeataGlobalOutcomeResolver.Resolution.ALREADY_RESOLVED));

        var batch = new SeataOutboxOutcomeRecovery(outbox, coordinator).recover(Duration.ofSeconds(5), 10);

        assertEquals(new SeataOutboxOutcomeRecovery.Batch(4, 1, 1, 1, 1), batch);
        verify(coordinator).reconcile("commit");
        verify(coordinator).reconcile("rollback");
        verify(coordinator).reconcile("held");
        verify(coordinator).reconcile("raced");
    }

    @Test
    void storageRejectsUnboundedRecoveryQueries() {
        var outbox = new JdbcOutbox(mock(JdbcTemplate.class), mock(PlatformTransactionManager.class));
        assertThrows(IllegalArgumentException.class,
                () -> outbox.findUnresolvedGlobalXids(Duration.ofSeconds(-1), 1));
        assertThrows(IllegalArgumentException.class,
                () -> outbox.findUnresolvedGlobalXids(Duration.ofDays(2), 1));
        assertThrows(IllegalArgumentException.class,
                () -> outbox.findUnresolvedGlobalXids(Duration.ZERO, 0));
        assertThrows(IllegalArgumentException.class,
                () -> outbox.findUnresolvedGlobalXids(Duration.ZERO, 101));
    }

    private static SeataOutboxOutcomeCoordinator.Reconciliation result(
            SeataGlobalOutcomeResolver.Resolution resolution) {
        return new SeataOutboxOutcomeCoordinator.Reconciliation(
                resolution, SeataGlobalOutcomeResolver.ObservedStatus.UNKNOWN, null);
    }
}
