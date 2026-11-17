package com.roamly.merchant.repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** 只读merchant自有入驻申请事实，不连接账号或其他服务数据库。 */
@Repository
public class MerchantApplicationExportRepository {
    private final JdbcTemplate jdbc;

    public MerchantApplicationExportRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** 按主键稳定读取至多10001行，用额外一行识别同步导出超限。 */
    public List<List<String>> exportRows() {
        return jdbc.query("""
                SELECT id,merchant_account_id,status,shop_name,city_code,
                       submitted_at,reviewed_at
                  FROM merchant_application ORDER BY id LIMIT 10001
                """, (result, index) -> values(result, "id", "merchant_account_id",
                        "status", "shop_name", "city_code", "submitted_at", "reviewed_at"));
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
