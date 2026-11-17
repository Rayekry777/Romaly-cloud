package com.roamly.infrastructure.event;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class SeataOutboxOutcomeCoordinatorTest {
    private static final Clock FIXED_CLOCK = Clock.fixed(Instant.parse("2026-09-26T12:00:00Z"), ZoneOffset.UTC);

    @Test
    void queriedCommitReleasesEveryUnknownEventWithBoundedEvidence() throws Exception {
        JdbcOutbox outbox = mock(JdbcOutbox.class);
        SeataGlobalStatusSource source = mock(SeataGlobalStatusSource.class);
        when(source.queryStatusName("xid-commit")).thenReturn("Committed");
        String evidence = "seata-tc-query;status=Committed;observedAt=2026-09-26T12:00:00Z";
        when(outbox.resolveGlobalOutcome("xid-commit", JdbcOutbox.GlobalOutcome.COMMITTED, evidence)).thenReturn(2);

        var result = coordinator(source, outbox).reconcile("xid-commit");

        assertEquals(SeataGlobalOutcomeResolver.Resolution.COMMITTED, result.resolution());
        assertEquals(SeataGlobalOutcomeResolver.ObservedStatus.COMMITTED, result.observedStatus());
        verify(outbox).resolveGlobalOutcome("xid-commit", JdbcOutbox.GlobalOutcome.COMMITTED, evidence);
    }

    @Test
    void queriedRollbackAndTimeoutRollbackCancelUnknownEvents() throws Exception {
        for (String status : new String[]{"Rollbacked", "TimeoutRollbacked"}) {
            JdbcOutbox outbox = mock(JdbcOutbox.class);
            SeataGlobalStatusSource source = mock(SeataGlobalStatusSource.class);
            when(source.queryStatusName("xid-rollback")).thenReturn(status);
            String evidence = "seata-tc-query;status=" + status + ";observedAt=2026-09-26T12:00:00Z";
            when(outbox.resolveGlobalOutcome("xid-rollback", JdbcOutbox.GlobalOutcome.ROLLED_BACK, evidence)).thenReturn(1);

            var result = coordinator(source, outbox).reconcile("xid-rollback");

            assertEquals(SeataGlobalOutcomeResolver.Resolution.ROLLED_BACK, result.resolution());
            verify(outbox).resolveGlobalOutcome("xid-rollback", JdbcOutbox.GlobalOutcome.ROLLED_BACK, evidence);
        }
    }

    @Test
    void progressFinishedAndFutureUnknownStatesStayHeld() throws Exception {
        for (String status : new String[]{"Begin", "AsyncCommitting", "Rollbacking", "Finished", "FutureStatus"}) {
            JdbcOutbox outbox = mock(JdbcOutbox.class);
            SeataGlobalStatusSource source = mock(SeataGlobalStatusSource.class);
            when(source.queryStatusName("xid-held")).thenReturn(status);

            var result = coordinator(source, outbox).reconcile("xid-held");

            assertEquals(SeataGlobalOutcomeResolver.Resolution.HELD, result.resolution(), status);
            verifyNoInteractions(outbox);
        }
    }

    @Test
    void coordinatorFailureStaysHeldWithoutMutatingOutbox() throws Exception {
        JdbcOutbox outbox = mock(JdbcOutbox.class);
        SeataGlobalStatusSource source = mock(SeataGlobalStatusSource.class);
        when(source.queryStatusName("xid-unavailable")).thenThrow(new IOException("coordinator unavailable"));

        var result = coordinator(source, outbox).reconcile("xid-unavailable");

        assertEquals(SeataGlobalOutcomeResolver.Resolution.HELD, result.resolution());
        assertEquals(SeataGlobalOutcomeResolver.ObservedStatus.QUERY_FAILED, result.observedStatus());
        assertEquals("IOException", result.diagnostic());
        verifyNoInteractions(outbox);
    }

    @Test
    void mapsEveryKnownSeataStatusAndFailsClosedForVersionDrift() {
        Map<String, SeataGlobalOutcomeResolver.ObservedStatus> known = Map.ofEntries(
                Map.entry("UnKnown", SeataGlobalOutcomeResolver.ObservedStatus.UNKNOWN),
                Map.entry("Begin", SeataGlobalOutcomeResolver.ObservedStatus.BEGIN),
                Map.entry("Committing", SeataGlobalOutcomeResolver.ObservedStatus.COMMITTING),
                Map.entry("CommitRetrying", SeataGlobalOutcomeResolver.ObservedStatus.COMMIT_RETRYING),
                Map.entry("Rollbacking", SeataGlobalOutcomeResolver.ObservedStatus.ROLLBACKING),
                Map.entry("RollbackRetrying", SeataGlobalOutcomeResolver.ObservedStatus.ROLLBACK_RETRYING),
                Map.entry("TimeoutRollbacking", SeataGlobalOutcomeResolver.ObservedStatus.TIMEOUT_ROLLBACKING),
                Map.entry("TimeoutRollbackRetrying", SeataGlobalOutcomeResolver.ObservedStatus.TIMEOUT_ROLLBACK_RETRYING),
                Map.entry("AsyncCommitting", SeataGlobalOutcomeResolver.ObservedStatus.ASYNC_COMMITTING),
                Map.entry("Committed", SeataGlobalOutcomeResolver.ObservedStatus.COMMITTED),
                Map.entry("CommitFailed", SeataGlobalOutcomeResolver.ObservedStatus.COMMIT_FAILED),
                Map.entry("Rollbacked", SeataGlobalOutcomeResolver.ObservedStatus.ROLLBACKED),
                Map.entry("RollbackFailed", SeataGlobalOutcomeResolver.ObservedStatus.ROLLBACK_FAILED),
                Map.entry("TimeoutRollbacked", SeataGlobalOutcomeResolver.ObservedStatus.TIMEOUT_ROLLBACKED),
                Map.entry("TimeoutRollbackFailed", SeataGlobalOutcomeResolver.ObservedStatus.TIMEOUT_ROLLBACK_FAILED),
                Map.entry("Finished", SeataGlobalOutcomeResolver.ObservedStatus.FINISHED),
                Map.entry("CommitRetryTimeout", SeataGlobalOutcomeResolver.ObservedStatus.COMMIT_RETRY_TIMEOUT),
                Map.entry("RollbackRetryTimeout", SeataGlobalOutcomeResolver.ObservedStatus.ROLLBACK_RETRY_TIMEOUT),
                Map.entry("Deleting", SeataGlobalOutcomeResolver.ObservedStatus.DELETING),
                Map.entry("StopCommitOrCommitRetry", SeataGlobalOutcomeResolver.ObservedStatus.STOP_COMMIT_OR_COMMIT_RETRY),
                Map.entry("StopRollbackOrRollbackRetry", SeataGlobalOutcomeResolver.ObservedStatus.STOP_ROLLBACK_OR_ROLLBACK_RETRY));
        known.forEach((name, expected) -> assertEquals(expected,
                SeataGlobalOutcomeResolver.ObservedStatus.fromSeataName(name), name));
        assertEquals(SeataGlobalOutcomeResolver.ObservedStatus.UNKNOWN,
                SeataGlobalOutcomeResolver.ObservedStatus.fromSeataName("new-status-from-future-version"));
    }

    private static SeataOutboxOutcomeCoordinator coordinator(SeataGlobalStatusSource source, JdbcOutbox outbox) {
        return new SeataOutboxOutcomeCoordinator(source, new SeataGlobalOutcomeResolver(outbox), FIXED_CLOCK);
    }
}
