package com.roamly.product.repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** 只读product自有商品事实，不连接门店或其他服务数据库。 */
@Repository
public class ProductExportRepository {
    private final JdbcTemplate jdbc;

    public ProductExportRepository(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    /** 按主键稳定读取至多10001行，用额外一行识别同步导出超限。 */
    public List<List<String>> exportRows() {
        return jdbc.query("""
                SELECT id,shop_id,product_type,title,price_amount,total_stock,
                       available_stock,sold_count,review_status,sale_status
                  FROM voucher_product ORDER BY id LIMIT 10001
                """, (result, index) -> values(result, "id", "shop_id", "product_type",
                        "title", "price_amount", "total_stock", "available_stock",
                        "sold_count", "review_status", "sale_status"));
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
