package com.roamly.trade.repository;

import com.roamly.trade.event.TradeOrderDelayConsumer;

import com.roamly.api.event.DomainEvent;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Records delayed-order message consumption in the same trade branch as the order transition. */
@Repository
public class TradeOrderEventConsumptionStore {
    public static final String CONSUMER = TradeOrderDelayConsumer.CONSUMER_GROUP;
    private final JdbcTemplate jdbc;

    public TradeOrderEventConsumptionStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** Returns false for an already committed event; a surrounding rollback removes a new claim. */
    public boolean record(DomainEvent event) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Delayed-order consumption must share the trade transaction");
        }
        try {
            return jdbc.update("""
                    INSERT INTO event_consumption(
                      consumer_name,event_id,aggregate_type,aggregate_id,aggregate_version)
                    VALUES(?,?,?,?,?)
                    """, CONSUMER, event.eventId(), event.aggregateType(), event.aggregateId(),
                    event.aggregateVersion()) == 1;
        } catch (DuplicateKeyException duplicate) {
            return false;
        }
    }
}
