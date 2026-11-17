package com.roamly.infrastructure.event;

import org.junit.jupiter.api.Test;

import java.util.EnumSet;

import static com.roamly.infrastructure.event.SeataGlobalOutcomeResolver.ObservedStatus;
import static com.roamly.infrastructure.event.SeataGlobalOutcomeResolver.Resolution;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class SeataGlobalOutcomeResolverTest {
    @Test
    void onlyExplicitCommitReleasesUnknownOutbox() {
        JdbcOutbox outbox = mock(JdbcOutbox.class);
        when(outbox.resolveGlobalOutcome("xid-commit", JdbcOutbox.GlobalOutcome.COMMITTED, "tc-commit-evidence"))
                .thenReturn(1);
        var resolver = new SeataGlobalOutcomeResolver(outbox);

        assertEquals(Resolution.COMMITTED,
                resolver.resolve("xid-commit", ObservedStatus.COMMITTED, "tc-commit-evidence"));
        verify(outbox).resolveGlobalOutcome("xid-commit", JdbcOutbox.GlobalOutcome.COMMITTED, "tc-commit-evidence");
    }

    @Test
    void explicitRollbackAndTimeoutRollbackCancelUnknownOutbox() {
        JdbcOutbox outbox = mock(JdbcOutbox.class);
        when(outbox.resolveGlobalOutcome("xid-rollback", JdbcOutbox.GlobalOutcome.ROLLED_BACK, "tc-rollback-evidence"))
                .thenReturn(1);
        when(outbox.resolveGlobalOutcome("xid-timeout", JdbcOutbox.GlobalOutcome.ROLLED_BACK, "tc-timeout-evidence"))
                .thenReturn(1);
        var resolver = new SeataGlobalOutcomeResolver(outbox);

        assertEquals(Resolution.ROLLED_BACK,
                resolver.resolve("xid-rollback", ObservedStatus.ROLLBACKED, "tc-rollback-evidence"));
        assertEquals(Resolution.ROLLED_BACK,
                resolver.resolve("xid-timeout", ObservedStatus.TIMEOUT_ROLLBACKED, "tc-timeout-evidence"));
    }

    @Test
    void progressingFinishedUnknownAndMissingStatesRemainHeld() {
        EnumSet<ObservedStatus> ambiguous = EnumSet.allOf(ObservedStatus.class);
        ambiguous.remove(ObservedStatus.COMMITTED);
        ambiguous.remove(ObservedStatus.ROLLBACKED);
        ambiguous.remove(ObservedStatus.TIMEOUT_ROLLBACKED);
        for (ObservedStatus status : ambiguous) {
            JdbcOutbox outbox = mock(JdbcOutbox.class);
            assertEquals(Resolution.HELD,
                    new SeataGlobalOutcomeResolver(outbox).resolve("xid-held", status, null), status.name());
            verifyNoInteractions(outbox);
        }
    }

    @Test
    void repeatedOrConflictingEvidenceCannotRewriteResolvedOutcome() {
        JdbcOutbox outbox = mock(JdbcOutbox.class);
        when(outbox.resolveGlobalOutcome("xid-existing", JdbcOutbox.GlobalOutcome.COMMITTED, "later-evidence"))
                .thenReturn(0);
        var resolver = new SeataGlobalOutcomeResolver(outbox);
        assertEquals(Resolution.ALREADY_RESOLVED,
                resolver.resolve("xid-existing", ObservedStatus.COMMITTED, "later-evidence"));
        verify(outbox, never()).resolveGlobalOutcome("xid-existing", JdbcOutbox.GlobalOutcome.ROLLED_BACK, "later-evidence");
    }

    @Test
    void explicitOutcomeRequiresBoundedEvidenceAndCanResolveEveryEventInOneTransaction() {
        JdbcOutbox outbox = mock(JdbcOutbox.class);
        var resolver = new SeataGlobalOutcomeResolver(outbox);
        assertThrows(IllegalArgumentException.class,
                () -> resolver.resolve("xid", ObservedStatus.COMMITTED, " "));
        assertThrows(IllegalArgumentException.class,
                () -> resolver.resolve("xid", ObservedStatus.COMMITTED, "x".repeat(256)));
        assertThrows(IllegalArgumentException.class,
                () -> resolver.resolve(" ", ObservedStatus.COMMITTED, "evidence"));
        when(outbox.resolveGlobalOutcome("xid-many", JdbcOutbox.GlobalOutcome.COMMITTED, "evidence"))
                .thenReturn(2);
        assertEquals(Resolution.COMMITTED,
                resolver.resolve("xid-many", ObservedStatus.COMMITTED, "evidence"));
    }
}
