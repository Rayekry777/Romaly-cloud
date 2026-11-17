package com.roamly.finance.repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** 只访问finance自有服务费规则和不可变资金账本。 */
@Repository
public class FinanceLedgerRepository {
    private final JdbcTemplate jdbc;

    public FinanceLedgerRepository(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    /** 查询指定作用域最新规则；空门店表示平台默认规则。 */
    public Rule findLatestRule(Long shopId) {
        List<Rule> rows = jdbc.query("SELECT * FROM commission_rule WHERE " + scope(shopId)
                        + " ORDER BY effective_from DESC,id DESC LIMIT 1",
                (rs, row) -> rule(rs), parameters(shopId));
        return rows.isEmpty() ? null : rows.getFirst();
    }

    /** 锁定指定作用域最新规则及对应索引区间，串行化同作用域更新。 */
    public Rule lockLatestRule(Long shopId) {
        List<Rule> rows = jdbc.query("SELECT * FROM commission_rule WHERE " + scope(shopId)
                        + " ORDER BY effective_from DESC,id DESC LIMIT 1 FOR UPDATE",
                (rs, row) -> rule(rs), parameters(shopId));
        return rows.isEmpty() ? null : rows.getFirst();
    }

    /** 关闭仍处于生效区间的旧规则。 */
    public int closeRule(long id, int expectedVersion, LocalDateTime effectiveTo) {
        return jdbc.update("""
                UPDATE commission_rule SET effective_to=?,update_time=?
                 WHERE id=? AND version=? AND effective_to IS NULL
                """, effectiveTo, effectiveTo, id, expectedVersion);
    }

    /** 追加一条新规则，历史规则不可覆盖。 */
    public int insertRule(long id, Long shopId, int rateBps, LocalDateTime effectiveFrom,
            int version) {
        return jdbc.update("""
                INSERT INTO commission_rule
                  (id,shop_id,rate_bps,effective_from,effective_to,version,create_time,update_time)
                VALUES (?,?,?,?,NULL,?,?,?)
                """, id, shopId, rateBps, effectiveFrom, version, effectiveFrom, effectiveFrom);
    }

    /** 按发生时间和ID稳定倒序读取不可变账本。 */
    public LedgerPage findLedger(int page, int size) {
        Long total = jdbc.queryForObject("SELECT COUNT(*) FROM fund_ledger_entry", Long.class);
        List<LedgerEntry> items = jdbc.query("""
                SELECT id,shop_id,order_id,voucher_id,business_event_id,entry_type,
                       account_side,amount,commission_rate_bps,service_fee_base_amount,
                       occurred_time
                  FROM fund_ledger_entry
                 ORDER BY occurred_time DESC,id DESC LIMIT ? OFFSET ?
                """, (rs, row) -> ledger(rs), size, (long) (page - 1) * size);
        return new LedgerPage(items, total == null ? 0L : total);
    }

    /** 直接在finance库汇总平台资金事实，避免把全量账本加载进JVM。 */
    public Summary summarize() {
        return summarize(null);
    }

    /** 直接在finance库汇总指定门店资金事实；空门店表示平台全部门店。 */
    public Summary summarize(Long shopId) {
        String sql = """
                SELECT
                  COALESCE(SUM(CASE WHEN entry_type IN ('PAYMENT_FROZEN','REFUND_REVERSED')
                                    THEN amount ELSE 0 END),0) frozen_amount,
                  COALESCE(SUM(CASE WHEN entry_type IN ('REDEMPTION_RECOGNIZED',
                                    'REDEMPTION_REVERSED','REFUND_REVENUE_REVERSED')
                                    THEN amount ELSE 0 END),0) recognized_amount,
                  COALESCE(SUM(CASE WHEN entry_type IN ('SERVICE_FEE_RECOGNIZED',
                                    'COMMISSION_RECOGNIZED') THEN ABS(amount)
                                    WHEN entry_type IN ('SERVICE_FEE_REVERSED',
                                    'COMMISSION_REVERSED','SERVICE_FEE_REFUNDED')
                                    THEN -ABS(amount) ELSE 0 END),0) service_fee_amount,
                  COALESCE(SUM(CASE WHEN entry_type='REFUND_REVERSED'
                                    THEN ABS(amount) ELSE 0 END),0) refunded_amount
                  FROM fund_ledger_entry
                """ + (shopId == null ? "" : " WHERE shop_id=?");
        return jdbc.queryForObject(sql, (rs, row) -> new Summary(rs.getLong("frozen_amount"),
                rs.getLong("recognized_amount"), rs.getLong("service_fee_amount"),
                rs.getLong("refunded_amount")), parameters(shopId));
    }

    /** 查询指定门店在给定时刻的规则，未命中时由调用方回退平台规则。 */
    public Rule findActiveRule(Long shopId, LocalDateTime occurredAt) {
        List<Rule> rows = jdbc.query("SELECT * FROM commission_rule WHERE " + scope(shopId)
                        + " AND effective_from<=? AND (effective_to IS NULL OR effective_to>?)"
                        + " ORDER BY effective_from DESC,id DESC LIMIT 1",
                (rs, row) -> rule(rs), activeParameters(shopId, occurredAt));
        return rows.isEmpty() ? null : rows.getFirst();
    }

    private String scope(Long shopId) { return shopId == null ? "shop_id IS NULL" : "shop_id=?"; }
    private Object[] parameters(Long shopId) { return shopId == null ? new Object[0] : new Object[]{shopId}; }
    private Object[] activeParameters(Long shopId, LocalDateTime occurredAt) {
        return shopId == null
                ? new Object[]{occurredAt, occurredAt}
                : new Object[]{shopId, occurredAt, occurredAt};
    }

    private Rule rule(ResultSet rs) throws SQLException {
        return new Rule(rs.getLong("id"), rs.getObject("shop_id", Long.class),
                rs.getInt("rate_bps"), time(rs, "effective_from"),
                time(rs, "effective_to"), rs.getInt("version"));
    }

    private LedgerEntry ledger(ResultSet rs) throws SQLException {
        return new LedgerEntry(rs.getLong("id"), rs.getObject("shop_id", Long.class),
                rs.getObject("order_id", Long.class), rs.getObject("voucher_id", Long.class),
                rs.getString("business_event_id"), rs.getString("entry_type"),
                rs.getString("account_side"), rs.getLong("amount"),
                rs.getObject("commission_rate_bps", Integer.class),
                rs.getObject("service_fee_base_amount", Long.class), time(rs, "occurred_time"));
    }

    private LocalDateTime time(ResultSet rs, String name) throws SQLException {
        var value = rs.getTimestamp(name);
        return value == null ? null : value.toLocalDateTime();
    }

    public record Rule(long id, Long shopId, int rateBps, LocalDateTime effectiveFrom,
            LocalDateTime effectiveTo, int version) {}
    public record LedgerEntry(long id, Long shopId, Long orderId, Long voucherId,
            String businessEventId, String entryType, String accountSide, long amount,
            Integer commissionRateBps, Long serviceFeeBaseAmount,
            LocalDateTime occurredTime) {}
    public record LedgerPage(List<LedgerEntry> items, long total) {
        public LedgerPage { items = List.copyOf(items); }
    }
    public record Summary(long frozenAmount, long recognizedAmount, long serviceFeeAmount,
            long refundedAmount) {}
}
