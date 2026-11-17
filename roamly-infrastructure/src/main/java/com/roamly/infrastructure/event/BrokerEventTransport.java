package com.roamly.infrastructure.event;

/** Sends a committed event outside the business transaction and reports broker acceptance. */
public interface BrokerEventTransport {
    /** Sends one leased event; the caller confirms or retries the same lease. */
    void send(JdbcOutbox.Delivery delivery);
}
