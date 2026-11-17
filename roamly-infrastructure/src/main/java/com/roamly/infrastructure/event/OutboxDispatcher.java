package com.roamly.infrastructure.event;

import java.time.Duration;
import java.util.Objects;

/** Coordinates the local Outbox lease with a broker transport outside any business transaction. */
public final class OutboxDispatcher {
    private final JdbcOutbox outbox;
    private final BrokerEventTransport transport;
    private final Duration lease;
    private final Duration retryDelay;

    /** Creates a dispatcher with bounded lease and retry intervals. */
    public OutboxDispatcher(JdbcOutbox outbox, BrokerEventTransport transport,
            Duration lease, Duration retryDelay) {
        this.outbox = Objects.requireNonNull(outbox);
        this.transport = Objects.requireNonNull(transport);
        if (lease.isZero() || lease.isNegative() || lease.compareTo(Duration.ofMinutes(5)) > 0
                || retryDelay.isNegative()) throw new IllegalArgumentException("Invalid dispatcher timing");
        this.lease = lease;
        this.retryDelay = retryDelay;
    }

    /** Leases and sends at most one event; returns false when no committed event is due. */
    public boolean dispatchOnce(String producer, String eventType) {
        JdbcOutbox.Delivery delivery = outbox.claim(lease, producer, eventType);
        if (delivery == null) return false;
        try {
            transport.send(delivery);
            outbox.confirm(delivery);
        } catch (RuntimeException exception) {
            outbox.retry(delivery, retryDelay);
        }
        return true;
    }
}
