package com.roamly.infrastructure.event;

import java.time.Duration;
import java.util.Objects;

/** Finite recovery batch for UNKNOWN Outbox rows; scheduling and alerting remain service-owned. */
public final class SeataOutboxOutcomeRecovery {
    private final JdbcOutbox outbox;
    private final SeataOutboxOutcomeCoordinator coordinator;

    public SeataOutboxOutcomeRecovery(JdbcOutbox outbox, SeataOutboxOutcomeCoordinator coordinator) {
        this.outbox = Objects.requireNonNull(outbox);
        this.coordinator = Objects.requireNonNull(coordinator);
    }

    public Batch recover(Duration minimumAge, int limit) {
        int committed = 0, rolledBack = 0, held = 0, alreadyResolved = 0;
        var xids = outbox.findUnresolvedGlobalXids(minimumAge, limit);
        for (String xid : xids) {
            var resolution = coordinator.reconcile(xid).resolution();
            switch (resolution) {
                case COMMITTED -> committed++;
                case ROLLED_BACK -> rolledBack++;
                case HELD -> held++;
                case ALREADY_RESOLVED -> alreadyResolved++;
            }
        }
        return new Batch(xids.size(), committed, rolledBack, held, alreadyResolved);
    }

    public record Batch(int scanned, int committed, int rolledBack, int held, int alreadyResolved) {}
}
