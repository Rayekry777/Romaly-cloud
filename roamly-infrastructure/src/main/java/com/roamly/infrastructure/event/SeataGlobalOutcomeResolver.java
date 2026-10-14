package com.roamly.infrastructure.event;

import java.util.Objects;

/** Fail-closed bridge from durable Seata outcome evidence to an existing local Outbox. */
public final class SeataGlobalOutcomeResolver {
    private final JdbcOutbox outbox;

    public SeataGlobalOutcomeResolver(JdbcOutbox outbox) {
        this.outbox = Objects.requireNonNull(outbox);
    }

    public enum ObservedStatus {
        BEGIN,
        COMMITTING,
        COMMIT_RETRYING,
        ASYNC_COMMITTING,
        COMMITTED,
        COMMIT_FAILED,
        ROLLBACKING,
        ROLLBACK_RETRYING,
        TIMEOUT_ROLLBACKING,
        TIMEOUT_ROLLBACK_RETRYING,
        ROLLBACKED,
        ROLLBACK_FAILED,
        TIMEOUT_ROLLBACKED,
        TIMEOUT_ROLLBACK_FAILED,
        FINISHED,
        UNKNOWN,
        NOT_FOUND,
        QUERY_FAILED
    }

    public enum Resolution { HELD, COMMITTED, ROLLED_BACK, ALREADY_RESOLVED }

    /** Evidence must identify the durable source/query; transient status text alone is insufficient. */
    public Resolution resolve(String xid, ObservedStatus status, String evidence) {
        if (xid == null || xid.isBlank() || status == null)
            throw new IllegalArgumentException("XID and observed status are required");
        JdbcOutbox.GlobalOutcome outcome = switch (status) {
            case COMMITTED -> JdbcOutbox.GlobalOutcome.COMMITTED;
            case ROLLBACKED, TIMEOUT_ROLLBACKED -> JdbcOutbox.GlobalOutcome.ROLLED_BACK;
            default -> null;
        };
        if (outcome == null) return Resolution.HELD;
        if (evidence == null || evidence.isBlank() || evidence.length() > 255)
            throw new IllegalArgumentException("Durable outcome evidence is required");
        int updated = outbox.resolveGlobalOutcome(xid, outcome, evidence);
        if (updated == 0) return Resolution.ALREADY_RESOLVED;
        return outcome == JdbcOutbox.GlobalOutcome.COMMITTED ? Resolution.COMMITTED : Resolution.ROLLED_BACK;
    }
}
