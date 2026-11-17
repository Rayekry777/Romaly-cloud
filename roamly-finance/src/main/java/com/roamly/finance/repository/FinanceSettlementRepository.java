package com.roamly.finance.repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** 只读访问finance自有结算批次，不查询其他服务数据库。 */
@Repository
public class FinanceSettlementRepository {
    private final JdbcTemplate jdbc;

    public FinanceSettlementRepository(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    /** 按结算日期和ID稳定倒序查询全部批次。 */
    public SettlementPage findAll(int page, int size) {
        Long total = jdbc.queryForObject("SELECT COUNT(*) FROM settlement_batch", Long.class);
        List<SettlementBatch> items = jdbc.query("""
                SELECT id,shop_id,settlement_date,status,total_amount,failure_reason,processed_time
                  FROM settlement_batch
                 ORDER BY settlement_date DESC,id DESC LIMIT ? OFFSET ?
                """, (rs, row) -> settlement(rs), size, offset(page, size));
        return new SettlementPage(items, total == null ? 0L : total);
    }

    /** 按权威门店隔离并稳定倒序查询批次。 */
    public SettlementPage findByShop(long shopId, int page, int size) {
        Long total = jdbc.queryForObject(
                "SELECT COUNT(*) FROM settlement_batch WHERE shop_id=?", Long.class, shopId);
        List<SettlementBatch> items = jdbc.query("""
                SELECT id,shop_id,settlement_date,status,total_amount,failure_reason,processed_time
                  FROM settlement_batch WHERE shop_id=?
                 ORDER BY settlement_date DESC,id DESC LIMIT ? OFFSET ?
                """, (rs, row) -> settlement(rs), shopId, size, offset(page, size));
        return new SettlementPage(items, total == null ? 0L : total);
    }

    /** 查询管理端可见的单个批次。 */
    public SettlementBatch findById(long id) {
        return first(jdbc.query("""
                SELECT id,shop_id,settlement_date,status,total_amount,failure_reason,processed_time
                  FROM settlement_batch WHERE id=?
                """, (rs, row) -> settlement(rs), id));
    }

    /** 以批次ID和门店共同过滤，避免跨店详情泄露。 */
    public SettlementBatch findByIdAndShop(long id, long shopId) {
        return first(jdbc.query("""
                SELECT id,shop_id,settlement_date,status,total_amount,failure_reason,processed_time
                  FROM settlement_batch WHERE id=? AND shop_id=?
                """, (rs, row) -> settlement(rs), id, shopId));
    }

    private long offset(int page, int size) { return (long) (page - 1) * size; }

    private SettlementBatch first(List<SettlementBatch> rows) {
        return rows.isEmpty() ? null : rows.getFirst();
    }

    private SettlementBatch settlement(ResultSet rs) throws SQLException {
        var processed = rs.getTimestamp("processed_time");
        return new SettlementBatch(rs.getLong("id"), rs.getLong("shop_id"),
                rs.getObject("settlement_date", LocalDate.class), rs.getString("status"),
                rs.getLong("total_amount"), rs.getString("failure_reason"),
                processed == null ? null : processed.toLocalDateTime());
    }

    public record SettlementBatch(long id, long shopId, LocalDate settlementDate,
            String status, long totalAmount, String failureReason,
            LocalDateTime processedTime) {}

    public record SettlementPage(List<SettlementBatch> items, long total) {
        public SettlementPage { items = List.copyOf(items); }
    }
}
