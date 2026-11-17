package com.roamly.infrastructure.event;

import java.time.Clock;
import java.time.Instant;
import java.util.Objects;

/** Queries Seata outside a business transaction and applies only explicit terminal outcomes to Outbox. */
public final class SeataOutboxOutcomeCoordinator {
    private final SeataGlobalStatusSource statusSource;
    private final SeataGlobalOutcomeResolver resolver;
    private final Clock clock;

    public SeataOutboxOutcomeCoordinator(SeataGlobalStatusSource statusSource,
                                         SeataGlobalOutcomeResolver resolver) {
        this(statusSource, resolver, Clock.systemUTC());
    }

    SeataOutboxOutcomeCoordinator(SeataGlobalStatusSource statusSource,
                                  SeataGlobalOutcomeResolver resolver,
                                  Clock clock) {
        this.statusSource = Objects.requireNonNull(statusSource);
        this.resolver = Objects.requireNonNull(resolver);
        this.clock = Objects.requireNonNull(clock);
    }

    public Reconciliation reconcile(String xid) {
        if (xid == null || xid.isBlank()) throw new IllegalArgumentException("XID is required");
        try {
            String rawStatus = statusSource.queryStatusName(xid);
            SeataGlobalOutcomeResolver.ObservedStatus observed =
                    SeataGlobalOutcomeResolver.ObservedStatus.fromSeataName(rawStatus);
            String evidence = explicitEvidence(observed, rawStatus, clock.instant());
            return new Reconciliation(resolver.resolve(xid, observed, evidence), observed, null);
        } catch (Exception error) {
            return new Reconciliation(SeataGlobalOutcomeResolver.Resolution.HELD,
                    SeataGlobalOutcomeResolver.ObservedStatus.QUERY_FAILED,
                    error.getClass().getSimpleName());
        }
    }

    private static String explicitEvidence(SeataGlobalOutcomeResolver.ObservedStatus observed,
                                           String rawStatus,
                                           Instant observedAt) {
        if (observed != SeataGlobalOutcomeResolver.ObservedStatus.COMMITTED
                && observed != SeataGlobalOutcomeResolver.ObservedStatus.ROLLBACKED
                && observed != SeataGlobalOutcomeResolver.ObservedStatus.TIMEOUT_ROLLBACKED) return null;
        return "seata-tc-query;status=" + rawStatus + ";observedAt=" + observedAt;
    }

    public record Reconciliation(SeataGlobalOutcomeResolver.Resolution resolution,
                                 SeataGlobalOutcomeResolver.ObservedStatus observedStatus,
                                 String diagnostic) {}
}
