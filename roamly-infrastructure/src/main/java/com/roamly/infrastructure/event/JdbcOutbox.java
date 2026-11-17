package com.roamly.infrastructure.event;

import com.roamly.api.event.DomainEvent;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/** Stores events in the caller's local transaction and leases committed events for transaction-free transport. */
public final class JdbcOutbox {
    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final JsonMapper json=JsonMapper.builder().build();
    public JdbcOutbox(JdbcTemplate jdbc,PlatformTransactionManager manager) {
        this.jdbc=jdbc; this.tx=new TransactionTemplate(manager);
    }
    public record Delivery(DomainEvent event,String topic,String leaseToken) {}
    public enum GlobalOutcome { COMMITTED, ROLLED_BACK }

    /** A nonempty global XID holds the event until durable, explicit global-outcome evidence is recorded. */
    public void append(DomainEvent event,String topic,String globalXid) {
        if(!TransactionSynchronizationManager.isActualTransactionActive()
                || !TransactionSynchronizationManager.hasResource(jdbc.getDataSource()))
            throw new IllegalStateException("Outbox append must share the business transaction");
        if(topic==null || topic.isBlank() || topic.length()>96) throw new IllegalArgumentException("Invalid topic");
        jdbc.update("""
            INSERT INTO event_outbox(event_id,event_type,aggregate_type,aggregate_id,aggregate_version,
                occurred_at,trace_id,producer_service,topic,payload,global_xid,global_outcome)
            VALUES (?,?,?,?,?,?,?,?,?,?,?,?)
            """,event.eventId(),event.eventType(),event.aggregateType(),event.aggregateId(),event.aggregateVersion(),
            Timestamp.from(event.occurredAt()),event.traceId(),event.producerService(),topic,
            json.writeValueAsString(event.payload()),globalXid,globalXid==null ? "COMMITTED":"UNKNOWN");
    }

    /** Only a trusted transaction adapter may resolve UNKNOWN; absence/timeout is never commit evidence. */
    public int resolveGlobalOutcome(String xid,GlobalOutcome outcome,String evidence) {
        requireNoOuterTransaction();
        if(xid==null || xid.isBlank() || evidence==null || evidence.isBlank() || outcome==null)
            throw new IllegalArgumentException("Explicit global transaction evidence required");
        Objects.requireNonNull(outcome);
        return jdbc.update("""
            UPDATE event_outbox SET global_outcome=?,outcome_evidence=?,
              delivery_state=CASE WHEN ?='ROLLED_BACK' THEN 'CANCELLED' ELSE delivery_state END
            WHERE global_xid=? AND global_outcome='UNKNOWN'
            """,outcome.name(),evidence,outcome.name(),xid);
    }

    /** Finds distinct unresolved transactions without locking rows; duplicate recovery work is fenced by resolveGlobalOutcome. */
    public List<String> findUnresolvedGlobalXids(Duration minimumAge,int limit) {
        requireNoOuterTransaction();
        if(minimumAge==null || minimumAge.isNegative() || minimumAge.compareTo(Duration.ofDays(1))>0)
            throw new IllegalArgumentException("Invalid unresolved transaction age");
        if(limit<1 || limit>100) throw new IllegalArgumentException("Invalid recovery batch size");
        long offsetMicros=-minimumAge.toNanos()/1000;
        return jdbc.queryForList("""
            SELECT global_xid FROM event_outbox
            WHERE global_outcome='UNKNOWN' AND global_xid IS NOT NULL
              AND created_at<=TIMESTAMPADD(MICROSECOND,?,CURRENT_TIMESTAMP(6))
            GROUP BY global_xid ORDER BY MIN(created_at),global_xid LIMIT ?
            """,String.class,offsetMicros,limit);
    }

    /** Claims one due event under a short row lock; SENT rows become retryable after lease expiry. */
    public Delivery claim(Duration lease) { return claimMatching(lease,null,null); }

    /** A dedicated transport must only claim its producer and event type; other domain events stay untouched. */
    public Delivery claim(Duration lease,String producer,String eventType) {
        if(producer==null || !producer.matches("roamly-[a-z-]{1,32}") || eventType==null || !eventType.matches("[A-Za-z0-9._:-]{1,96}"))
            throw new IllegalArgumentException("Explicit producer and event type required");
        return claimMatching(lease,producer,eventType);
    }

    private Delivery claimMatching(Duration lease,String producer,String eventType) {
        requireNoOuterTransaction();
        if(lease.isNegative() || lease.isZero() || lease.compareTo(Duration.ofMinutes(5))>0)
            throw new IllegalArgumentException("Invalid publisher lease");
        return tx.execute(status->{
            String select="""
                SELECT event_id FROM event_outbox WHERE global_outcome='COMMITTED'
                  AND delivery_state IN ('PENDING','SENT') AND available_at<=CURRENT_TIMESTAMP(6)
                  AND (lease_until IS NULL OR lease_until<CURRENT_TIMESTAMP(6))
                """;
            if(producer!=null) select+=" AND producer_service=? AND event_type=?";
            select+=" ORDER BY created_at,event_id LIMIT 1 FOR UPDATE SKIP LOCKED";
            List<String> ids=producer==null ? jdbc.queryForList(select,String.class) : jdbc.queryForList(select,String.class,producer,eventType);
            if(ids.isEmpty()) return null;
            String id=ids.getFirst(),token=UUID.randomUUID().toString();
            jdbc.update("UPDATE event_outbox SET lease_token=?,lease_until=TIMESTAMPADD(MICROSECOND,?,CURRENT_TIMESTAMP(6)),delivery_state='SENT',attempts=attempts+1 WHERE event_id=?",
                token,lease.toNanos()/1000,id);
            return jdbc.queryForObject("SELECT * FROM event_outbox WHERE event_id=?",(rs,row)->new Delivery(
                new DomainEvent(rs.getString("event_id"),rs.getString("event_type"),rs.getString("aggregate_type"),
                    rs.getString("aggregate_id"),rs.getLong("aggregate_version"),rs.getTimestamp("occurred_at").toInstant(),
                    rs.getString("trace_id"),rs.getString("producer_service"),json.readTree(rs.getString("payload"))),
                rs.getString("topic"),token),id);
        });
    }

    /** Call only after the durable transport acknowledges acceptance; a stale lease cannot confirm a later attempt. */
    public boolean confirm(Delivery delivery) {
        requireNoOuterTransaction();
        return jdbc.update("""
            UPDATE event_outbox SET delivery_state='CONFIRMED',confirmed_at=CURRENT_TIMESTAMP(6),lease_until=NULL
            WHERE event_id=? AND lease_token=? AND lease_until>CURRENT_TIMESTAMP(6) AND delivery_state='SENT'
            """,delivery.event().eventId(),delivery.leaseToken())==1;
    }

    /** Retains the same event ID and delays the next retry; transport errors never remove business facts. */
    public boolean retry(Delivery delivery,Duration delay) {
        requireNoOuterTransaction();
        if(delay.isNegative()) throw new IllegalArgumentException("Negative retry delay");
        return jdbc.update("""
            UPDATE event_outbox SET available_at=TIMESTAMPADD(MICROSECOND,?,CURRENT_TIMESTAMP(6)),lease_until=NULL,lease_token=NULL
            WHERE event_id=? AND lease_token=? AND lease_until>CURRENT_TIMESTAMP(6) AND delivery_state='SENT'
            """,delay.toNanos()/1000,delivery.event().eventId(),delivery.leaseToken())==1;
    }
    private static void requireNoOuterTransaction() {
        if(TransactionSynchronizationManager.isActualTransactionActive())
            throw new IllegalStateException("Publisher coordination must not join a business transaction");
    }
}
