package com.roamly.trade.repository;

import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Persists and leases the post-Seata commit proof that trade must deliver to product.
 * The table is technical coordination state owned exclusively by trade.
 */
@Repository
public class ProductGlobalCommitDeliveryRepository {
    private static final String PRODUCT_BRANCH_EVENTS =
            "'OrderCreated','OrderClosed','PaymentSucceeded'";
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;

    public ProductGlobalCommitDeliveryRepository(JdbcTemplate jdbc,
            PlatformTransactionManager transactionManager) {
        this.jdbc = jdbc;
        this.transactions = new TransactionTemplate(transactionManager);
    }

    /** Registers the callback inside the same Seata branch as its source event. */
    public void registerInGlobalBranch(String xid, String sourceEventId) {
        if (xid == null || xid.isBlank()) return;
        int changed = jdbc.update("""
                INSERT IGNORE INTO product_global_commit_delivery(
                    global_xid,source_event_id,delivery_state,available_at)
                VALUES (?,?,'PENDING',CURRENT_TIMESTAMP(6))
                """, xid, sourceEventId);
        if (changed == 0) {
            Integer matching = jdbc.queryForObject("""
                    SELECT COUNT(*) FROM product_global_commit_delivery
                    WHERE global_xid=? AND source_event_id=?
                    """, Integer.class, xid, sourceEventId);
            if (matching == null || matching != 1) {
                throw new IllegalStateException("Product commit delivery XID has a different source event");
            }
        }
    }

    /** Repairs an absent row after an explicit global-commit callback from its source event. */
    public boolean ensure(String xid) {
        if (xid == null || xid.isBlank()) return false;
        int changed = jdbc.update("""
                INSERT IGNORE INTO product_global_commit_delivery(
                    global_xid,source_event_id,delivery_state,available_at)
                SELECT global_xid,MIN(event_id),'PENDING',CURRENT_TIMESTAMP(6)
                FROM event_outbox
                WHERE global_xid=? AND event_type IN (%s)
                GROUP BY global_xid
                """.formatted(PRODUCT_BRANCH_EVENTS), xid);
        return changed == 1;
    }

    /** Discovers callbacks missed after process interruption from explicitly committed trade events. */
    public int discoverCommitted() {
        return jdbc.update("""
                INSERT IGNORE INTO product_global_commit_delivery(
                    global_xid,source_event_id,delivery_state,available_at)
                SELECT global_xid,MIN(event_id),'PENDING',CURRENT_TIMESTAMP(6)
                FROM event_outbox
                WHERE global_xid IS NOT NULL
                  AND global_outcome='COMMITTED'
                  AND event_type IN (%s)
                GROUP BY global_xid
                """.formatted(PRODUCT_BRANCH_EVENTS));
    }

    /** Claims one due callback using a database-time lease safe for competing workers. */
    public Delivery claimNext(Duration lease) {
        int seconds = Math.toIntExact(lease.toSeconds());
        if (seconds < 5 || seconds > 300) {
            throw new IllegalArgumentException("Product commit delivery lease must be 5..300 seconds");
        }
        return transactions.execute(status -> {
            List<Delivery> candidates = jdbc.query("""
                    SELECT global_xid,source_event_id,attempts
                    FROM product_global_commit_delivery
                    WHERE (delivery_state='PENDING' AND available_at<=CURRENT_TIMESTAMP(6))
                       OR (delivery_state='PROCESSING' AND lease_until<CURRENT_TIMESTAMP(6))
                    ORDER BY available_at,created_at,global_xid
                    LIMIT 1 FOR UPDATE SKIP LOCKED
                    """, (row, index) -> new Delivery(row.getString("global_xid"),
                            row.getString("source_event_id"), null, row.getInt("attempts") + 1));
            if (candidates.isEmpty()) return null;
            Delivery candidate = candidates.getFirst();
            String token = UUID.randomUUID().toString();
            int updated = jdbc.update("""
                    UPDATE product_global_commit_delivery
                    SET delivery_state='PROCESSING',attempts=attempts+1,
                        lease_token=?,lease_until=TIMESTAMPADD(SECOND,?,CURRENT_TIMESTAMP(6)),
                        last_failure_type=NULL
                    WHERE global_xid=?
                    """, token, seconds, candidate.xid());
            if (updated != 1) throw new IllegalStateException("Product commit delivery claim was lost");
            return new Delivery(candidate.xid(), candidate.sourceEventId(), token, candidate.attempt());
        });
    }

    /** Marks a successful synchronous callback without disturbing an already confirmed row. */
    public void confirmImmediately(String xid) {
        jdbc.update("""
                UPDATE product_global_commit_delivery
                SET delivery_state='CONFIRMED',confirmed_at=CURRENT_TIMESTAMP(6),
                    lease_token=NULL,lease_until=NULL,last_failure_type=NULL
                WHERE global_xid=? AND delivery_state<>'CONFIRMED'
                """, xid);
    }

    /** Retains a failed synchronous callback for bounded background retry. */
    public void deferImmediately(String xid, String failureType, Duration delay) {
        jdbc.update("""
                UPDATE product_global_commit_delivery
                SET attempts=attempts+1,available_at=TIMESTAMPADD(SECOND,?,CURRENT_TIMESTAMP(6)),
                    last_failure_type=?
                WHERE global_xid=? AND delivery_state='PENDING'
                """, delay.toSeconds(), bounded(failureType), xid);
    }

    /** Confirms a leased callback only for its current owner. */
    public boolean confirm(Delivery delivery) {
        return jdbc.update("""
                UPDATE product_global_commit_delivery
                SET delivery_state='CONFIRMED',confirmed_at=CURRENT_TIMESTAMP(6),
                    lease_token=NULL,lease_until=NULL,last_failure_type=NULL
                WHERE global_xid=? AND delivery_state='PROCESSING' AND lease_token=?
                """, delivery.xid(), delivery.leaseToken()) == 1;
    }

    /** Releases a failed leased callback for a later retry only for its current owner. */
    public boolean defer(Delivery delivery, String failureType, Duration delay) {
        return jdbc.update("""
                UPDATE product_global_commit_delivery
                SET delivery_state='PENDING',available_at=TIMESTAMPADD(SECOND,?,CURRENT_TIMESTAMP(6)),
                    lease_token=NULL,lease_until=NULL,last_failure_type=?
                WHERE global_xid=? AND delivery_state='PROCESSING' AND lease_token=?
                """, delay.toSeconds(), bounded(failureType), delivery.xid(),
                delivery.leaseToken()) == 1;
    }

    private String bounded(String value) {
        if (value == null || value.isBlank()) return "RuntimeException";
        return value.length() <= 128 ? value : value.substring(0, 128);
    }

    /** One callback claim and its fencing token. */
    public record Delivery(String xid, String sourceEventId, String leaseToken, int attempt) {}
}
