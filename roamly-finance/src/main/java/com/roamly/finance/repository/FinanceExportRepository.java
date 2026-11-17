package com.roamly.finance.repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** 只读导出finance自有退款、账本和结算事实。 */
@Repository
public class FinanceExportRepository {
    private final JdbcTemplate jdbc;

    public FinanceExportRepository(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    /** 最多读取10001行退款，用额外一行识别超限。 */
    public List<List<String>> refunds() {
        return jdbc.query("""
                SELECT id,voucher_id,order_id,user_id,amount,status,reason,
                       requested_time,processed_time
                  FROM voucher_refund ORDER BY id LIMIT 10001
                """, (rs, row) -> values(rs, "id", "voucher_id", "order_id", "user_id",
                        "amount", "status", "reason", "requested_time", "processed_time"));
    }

    /** 最多读取10001行不可变账本。 */
    public List<List<String>> ledger() {
        return jdbc.query("""
                SELECT id,shop_id,order_id,entry_type,account_side,amount,occurred_time
                  FROM fund_ledger_entry ORDER BY id LIMIT 10001
                """, (rs, row) -> values(rs, "id", "shop_id", "order_id", "entry_type",
                        "account_side", "amount", "occurred_time"));
    }

    /** 最多读取10001行历史结算批次。 */
    public List<List<String>> settlements() {
        return jdbc.query("""
                SELECT id,shop_id,settlement_date,total_amount,status,failure_reason,
                       processed_time
                  FROM settlement_batch ORDER BY id LIMIT 10001
                """, (rs, row) -> values(rs, "id", "shop_id", "settlement_date",
                        "total_amount", "status", "failure_reason", "processed_time"));
    }

    private List<String> values(ResultSet result, String... columns) throws SQLException {
        var values = new java.util.ArrayList<String>(columns.length);
        for (String column : columns) {
            Object value = result.getObject(column);
            values.add(value == null ? "" : value.toString());
        }
        return List.copyOf(values);
    }
}
