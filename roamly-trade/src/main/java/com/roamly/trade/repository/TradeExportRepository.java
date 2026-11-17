package com.roamly.trade.repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** 只读trade自有订单与核销事实，不连接其他服务数据库。 */
@Repository
public class TradeExportRepository {
    private final JdbcTemplate jdbc;

    public TradeExportRepository(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    /** 按主键稳定读取至多10001行订单，用额外一行识别同步导出超限。 */
    public List<List<String>> orders() {
        return jdbc.query("""
                SELECT id,user_id,shop_id,product_id,product_title,quantity,
                       pay_amount,status,create_time,pay_time
                  FROM voucher_order ORDER BY id LIMIT 10001
                """, (result, index) -> values(result, "id", "user_id", "shop_id",
                        "product_id", "product_title", "quantity", "pay_amount", "status",
                        "create_time", "pay_time"));
    }

    /** 按主键稳定读取至多10001行核销，用额外一行识别同步导出超限。 */
    public List<List<String>> redemptions() {
        return jdbc.query("""
                SELECT id,voucher_id,shop_id,merchant_account_id,use_count,status,
                       redeemed_time,reversed_time,reversal_reason
                  FROM voucher_redemption ORDER BY id LIMIT 10001
                """, (result, index) -> values(result, "id", "voucher_id", "shop_id",
                        "merchant_account_id", "use_count", "status", "redeemed_time",
                        "reversed_time", "reversal_reason"));
    }

    private List<String> values(ResultSet result, String... columns) throws SQLException {
        var values = new ArrayList<String>(columns.length);
        for (String column : columns) {
            Object value = result.getObject(column);
            values.add(value == null ? "" : value.toString());
        }
        return List.copyOf(values);
    }
}
