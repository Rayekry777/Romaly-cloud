package com.roamly.infrastructure.event;

import com.roamly.api.event.DomainEvent;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Commits message deduplication and consumer effects atomically; acknowledgement belongs after this method returns. */
public final class JdbcInbox {
    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    public JdbcInbox(JdbcTemplate jdbc,PlatformTransactionManager manager) {
        this.jdbc=jdbc; this.tx=new TransactionTemplate(manager);
    }
    /** Returns false only for an already committed event; effect failures roll back the deduplication insert. */
    public boolean consume(String consumer,DomainEvent event,Runnable effect) {
        if(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive())
            throw new IllegalStateException("Inbox must own its transaction so acknowledgement follows commit");
        if(consumer==null || consumer.isBlank() || consumer.length()>96) throw new IllegalArgumentException("Invalid consumer");
        return Boolean.TRUE.equals(tx.execute(status->{
            try {
                jdbc.update("INSERT INTO event_consumption(consumer_name,event_id,aggregate_type,aggregate_id,aggregate_version) VALUES (?,?,?,?,?)",
                    consumer,event.eventId(),event.aggregateType(),event.aggregateId(),event.aggregateVersion());
            } catch(DuplicateKeyException duplicate) { return false; }
            effect.run();
            return true;
        }));
    }
}
