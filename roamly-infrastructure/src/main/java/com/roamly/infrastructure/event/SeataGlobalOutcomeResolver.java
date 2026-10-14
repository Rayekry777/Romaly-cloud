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
        COMMIT_RETRY_TIMEOUT,
        ROLLBACK_RETRY_TIMEOUT,
        DELETING,
        STOP_COMMIT_OR_COMMIT_RETRY,
        STOP_ROLLBACK_OR_ROLLBACK_RETRY,
        FINISHED,
        UNKNOWN,
        NOT_FOUND,
        QUERY_FAILED;

        /** Maps Seata's public enum names without linking the shared infrastructure module to Seata. */
        public static ObservedStatus fromSeataName(String name) {
            if (name == null || name.isBlank()) return UNKNOWN;
            return switch (name) {
                case "Begin" -> BEGIN;
                case "Committing" -> COMMITTING;
                case "CommitRetrying" -> COMMIT_RETRYING;
                case "AsyncCommitting" -> ASYNC_COMMITTING;
                case "Committed" -> COMMITTED;
                case "CommitFailed" -> COMMIT_FAILED;
                case "Rollbacking" -> ROLLBACKING;
                case "RollbackRetrying" -> ROLLBACK_RETRYING;
                case "TimeoutRollbacking" -> TIMEOUT_ROLLBACKING;
                case "TimeoutRollbackRetrying" -> TIMEOUT_ROLLBACK_RETRYING;
                case "Rollbacked" -> ROLLBACKED;
                case "RollbackFailed" -> ROLLBACK_FAILED;
                case "TimeoutRollbacked" -> TIMEOUT_ROLLBACKED;
                case "TimeoutRollbackFailed" -> TIMEOUT_ROLLBACK_FAILED;
                case "CommitRetryTimeout" -> COMMIT_RETRY_TIMEOUT;
                case "RollbackRetryTimeout" -> ROLLBACK_RETRY_TIMEOUT;
                case "Deleting" -> DELETING;
                case "StopCommitOrCommitRetry" -> STOP_COMMIT_OR_COMMIT_RETRY;
                case "StopRollbackOrRollbackRetry" -> STOP_ROLLBACK_OR_ROLLBACK_RETRY;
                case "Finished" -> FINISHED;
                case "UnKnown" -> UNKNOWN;
                default -> UNKNOWN;
            };
        }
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
