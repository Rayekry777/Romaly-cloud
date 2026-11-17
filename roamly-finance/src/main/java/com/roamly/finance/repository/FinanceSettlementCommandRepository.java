package com.roamly.finance.repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** 结算批次生成、租约领取和结果回写仅访问finance自有事实表。 */
@Repository
public class FinanceSettlementCommandRepository {
    private static final String ELIGIBLE_TYPES = """
            'REDEMPTION_RECOGNIZED','SERVICE_FEE_RECOGNIZED','COMMISSION_RECOGNIZED',
            'REDEMPTION_REVERSED','SERVICE_FEE_REVERSED','COMMISSION_REVERSED',
            'REFUND_REVENUE_REVERSED','SERVICE_FEE_REFUNDED','SETTLEMENT_ADJUSTMENT'
            """;
    private final JdbcTemplate jdbc;

    public FinanceSettlementCommandRepository(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    /** 找出前一自然日存在尚未结算分录的门店。 */
    public List<Long> findCandidateShopIds(LocalDateTime from, LocalDateTime to, int limit) {
        return jdbc.query("""
                SELECT DISTINCT l.shop_id FROM fund_ledger_entry l
                 WHERE l.shop_id IS NOT NULL AND l.occurred_time>=? AND l.occurred_time<?
                   AND l.entry_type IN (""" + ELIGIBLE_TYPES + """
                   ) AND NOT EXISTS (SELECT 1 FROM settlement_item i
                                      WHERE i.ledger_entry_id=l.id)
                 ORDER BY l.shop_id LIMIT ?
                """, (rs, row) -> rs.getLong(1), from, to, limit);
    }

    /** 锁定一个门店在闭开时间区间内尚未结算的候选账本。 */
    public List<LedgerEntry> lockEligibleEntries(long shopId, LocalDateTime from,
            LocalDateTime to) {
        return jdbc.query("""
                SELECT l.id,l.entry_type,l.account_side,l.amount
                  FROM fund_ledger_entry l
                 WHERE l.shop_id=? AND l.occurred_time>=? AND l.occurred_time<?
                   AND l.entry_type IN (""" + ELIGIBLE_TYPES + """
                   ) AND NOT EXISTS (SELECT 1 FROM settlement_item i
                                      WHERE i.ledger_entry_id=l.id)
                 ORDER BY l.id FOR UPDATE
                """, (rs, row) -> new LedgerEntry(rs.getLong("id"),
                rs.getString("entry_type"), rs.getString("account_side"),
                rs.getLong("amount")), shopId, from, to);
    }

    public int insertBatch(long id, long shopId, LocalDate date, long total,
            LocalDateTime now) {
        return jdbc.update("""
                INSERT INTO settlement_batch
                  (id,shop_id,settlement_date,status,total_amount,version,create_time,update_time)
                VALUES (?,?,?,'PROCESSING',?,0,?,?)
                """, id, shopId, date, total, now, now);
    }

    public int insertItem(long id, long batchId, long ledgerEntryId, long amount) {
        return jdbc.update("INSERT INTO settlement_item(id,batch_id,ledger_entry_id,amount) "
                + "VALUES (?,?,?,?)", id, batchId, ledgerEntryId, amount);
    }

    public int insertAttempt(long id, long batchId, String key, long amount, String scenario) {
        return jdbc.update("""
                INSERT INTO settlement_attempt
                  (id,batch_id,idempotency_key,status,request_amount,mock_scenario,retry_count)
                VALUES (?,?,?,'WAITING',?,?,0)
                """, id, batchId, key, amount, scenario);
    }

    public SettlementBatch findByShopAndDate(long shopId, LocalDate date) {
        return first(jdbc.query("SELECT * FROM settlement_batch WHERE shop_id=? AND settlement_date=?",
                (rs, row) -> batch(rs), shopId, date));
    }

    /** 查询可运行或租约已过期的结算尝试。 */
    public List<Long> findRunnableAttemptIds(int limit, LocalDateTime now) {
        return jdbc.query("""
                SELECT id FROM settlement_attempt
                 WHERE ((status IN ('WAITING','RETRY_WAITING')
                         AND (next_retry_at IS NULL OR next_retry_at<=?)
                         AND (lease_until IS NULL OR lease_until<=CURRENT_TIMESTAMP(6)))
                     OR (status='PROCESSING' AND lease_until<=CURRENT_TIMESTAMP(6)))
                 ORDER BY id LIMIT ?
                """, (rs, row) -> rs.getLong(1), now, limit);
    }

    public int claimAttempt(long attemptId, String workerId, int leaseSeconds,
            LocalDateTime now) {
        return jdbc.update("""
                UPDATE settlement_attempt
                   SET status='PROCESSING',lease_owner=?,
                       lease_until=TIMESTAMPADD(SECOND,?,CURRENT_TIMESTAMP(6)),
                       started_time=COALESCE(started_time,?),retry_count=retry_count+1
                 WHERE id=? AND ((status IN ('WAITING','RETRY_WAITING')
                         AND (next_retry_at IS NULL OR next_retry_at<=?)
                         AND (lease_until IS NULL OR lease_until<=CURRENT_TIMESTAMP(6)))
                     OR (status='PROCESSING' AND lease_until<=CURRENT_TIMESTAMP(6)))
                """, workerId, leaseSeconds, now, attemptId, now);
    }

    public ExecutionAttempt findAttempt(long id, boolean lock) {
        return first(jdbc.query("SELECT *,lease_until>CURRENT_TIMESTAMP(6) AS lease_active "
                        + "FROM settlement_attempt WHERE id=?"
                        + (lock ? " FOR UPDATE" : ""),
                (rs, row) -> attempt(rs), id));
    }

    /** 按全局渠道幂等键查询原尝试，供公开重试安全重放。 */
    public ExecutionAttempt findAttemptByKey(String idempotencyKey) {
        return first(jdbc.query("SELECT *,lease_until>CURRENT_TIMESTAMP(6) AS lease_active "
                        + "FROM settlement_attempt WHERE idempotency_key=?",
                (rs, row) -> attempt(rs), idempotencyKey));
    }

    /** 唯一键竞争后使用锁定当前读观察已提交赢家，绕过可重复读旧快照。 */
    public ExecutionAttempt lockAttemptByKey(String idempotencyKey) {
        return first(jdbc.query("SELECT *,lease_until>CURRENT_TIMESTAMP(6) AS lease_active "
                        + "FROM settlement_attempt "
                        + "WHERE idempotency_key=? FOR UPDATE",
                (rs, row) -> attempt(rs), idempotencyKey));
    }

    public SettlementBatch lockBatch(long id) {
        return first(jdbc.query("SELECT * FROM settlement_batch WHERE id=? FOR UPDATE",
                (rs, row) -> batch(rs), id));
    }

    public int completeAttempt(long id, String reference, LocalDateTime now) {
        return jdbc.update("""
                UPDATE settlement_attempt SET status='SUCCESS',provider_reference=?,
                       failure_reason=NULL,lease_owner=NULL,lease_until=NULL,next_retry_at=NULL,
                       finished_time=? WHERE id=? AND status='PROCESSING'
                """, reference, now, id);
    }

    public int failAttempt(long id, String reason, LocalDateTime now) {
        return jdbc.update("""
                UPDATE settlement_attempt SET status='FAILED',failure_reason=?,
                       lease_owner=NULL,lease_until=NULL,next_retry_at=NULL,finished_time=?
                 WHERE id=? AND status='PROCESSING'
                """, bounded(reason), now, id);
    }

    public int completeBatch(long id, LocalDateTime now) {
        return jdbc.update("""
                UPDATE settlement_batch SET status='SUCCEEDED',failure_reason=NULL,
                       processed_time=?,version=version+1,update_time=?
                 WHERE id=? AND status='PROCESSING'
                """, now, now, id);
    }

    public int failBatch(long id, String reason, LocalDateTime now) {
        return jdbc.update("""
                UPDATE settlement_batch SET status='FAILED',failure_reason=?,
                       processed_time=?,version=version+1,update_time=?
                 WHERE id=? AND status='PROCESSING'
                """, bounded(reason), now, now, id);
    }

    /** 新幂等键重试时把失败批次重新推进为处理中，不改写明细。 */
    public int restartFailedBatch(long id, LocalDateTime now) {
        return jdbc.update("""
                UPDATE settlement_batch SET status='PROCESSING',failure_reason=NULL,
                       processed_time=NULL,version=version+1,update_time=?
                 WHERE id=? AND status='FAILED'
                """, now, id);
    }

    private String bounded(String value) {
        if (value == null) return "结算渠道执行失败";
        return value.length() <= 255 ? value : value.substring(0, 255);
    }
    private <T> T first(List<T> rows) { return rows.isEmpty() ? null : rows.getFirst(); }
    private SettlementBatch batch(ResultSet rs) throws SQLException {
        return new SettlementBatch(rs.getLong("id"), rs.getLong("shop_id"),
                rs.getObject("settlement_date", LocalDate.class), rs.getString("status"),
                rs.getLong("total_amount"), rs.getInt("version"));
    }
    private ExecutionAttempt attempt(ResultSet rs) throws SQLException {
        var lease = rs.getTimestamp("lease_until");
        return new ExecutionAttempt(rs.getLong("id"), rs.getLong("batch_id"),
                rs.getString("idempotency_key"), rs.getString("status"),
                rs.getLong("request_amount"), rs.getString("mock_scenario"),
                rs.getInt("retry_count"), rs.getString("lease_owner"),
                lease == null ? null : lease.toLocalDateTime(), rs.getBoolean("lease_active"));
    }

    public record LedgerEntry(long id, String entryType, String accountSide, long amount) {}
    public record SettlementBatch(long id, long shopId, LocalDate settlementDate,
            String status, long totalAmount, int version) {}
    public record ExecutionAttempt(long id, long batchId, String idempotencyKey,
            String status, long requestAmount, String mockScenario, int retryCount,
            String leaseOwner, LocalDateTime leaseUntil, boolean leaseActive) {}
}
