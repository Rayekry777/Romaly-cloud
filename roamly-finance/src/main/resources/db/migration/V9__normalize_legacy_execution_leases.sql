-- Worker constructors clamp both refund and settlement leases to at most 300 seconds.
-- During this single-instance transition, any farther future PROCESSING lease can only
-- be a legacy wall-clock offset and is expired at the database clock for safe reclaim.
UPDATE voucher_refund_attempt
   SET lease_until=CURRENT_TIMESTAMP(6)
 WHERE status='PROCESSING'
   AND lease_until>TIMESTAMPADD(SECOND,300,CURRENT_TIMESTAMP(6));

UPDATE settlement_attempt
   SET lease_until=CURRENT_TIMESTAMP(6)
 WHERE status='PROCESSING'
   AND lease_until>TIMESTAMPADD(SECOND,300,CURRENT_TIMESTAMP(6));

-- Waiting states never own a lease. Clear only stale ownership metadata; retry timing
-- and every business status remain unchanged.
UPDATE voucher_refund_attempt
   SET lease_owner=NULL,lease_until=NULL
 WHERE status IN ('WAITING','RETRY_WAITING')
   AND (lease_owner IS NOT NULL OR lease_until IS NOT NULL);

UPDATE settlement_attempt
   SET lease_owner=NULL,lease_until=NULL
 WHERE status IN ('WAITING','RETRY_WAITING')
   AND (lease_owner IS NOT NULL OR lease_until IS NOT NULL);
