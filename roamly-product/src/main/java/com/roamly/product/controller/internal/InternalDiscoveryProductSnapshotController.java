package com.roamly.product.controller.internal;

import com.roamly.api.discovery.DiscoveryProductSnapshot;
import com.roamly.api.discovery.DiscoverySnapshotPage;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Keyset-paged product authority snapshot used only to rebuild discovery display data. */
@RestController
@Validated
@SecurityRequirement(name = "ServiceIdentity")
public class InternalDiscoveryProductSnapshotController {
    private final JdbcTemplate jdbc;

    public InternalDiscoveryProductSnapshotController(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @GetMapping("/internal/v1/discovery/bootstrap/products")
    @Operation(summary = "读取商品发现权威快照",
            operationId = "InternalDiscoveryProductSnapshotController_products")
    public DiscoverySnapshotPage<DiscoveryProductSnapshot> products(
            @RequestParam(defaultValue = "0") @Min(0) long afterId,
            @RequestParam(defaultValue = "200") @Min(1) @Max(500) int limit) {
        List<DiscoveryProductSnapshot> rows = jdbc.query("""
                SELECT id,shop_id,title,sub_title,product_type,price_amount,market_amount,total_use_count,
                       sold_count,available_stock,review_status,sale_status,sale_begin_time,sale_end_time,
                       version,update_time
                  FROM voucher_product WHERE id>? ORDER BY id ASC LIMIT ?
                """, (rs, row) -> new DiscoveryProductSnapshot(rs.getLong("id"), rs.getLong("shop_id"),
                rs.getString("title"), rs.getString("sub_title"), rs.getString("product_type"),
                nullableLong(rs, "price_amount"), nullableLong(rs, "market_amount"),
                nullableInteger(rs, "total_use_count"), rs.getInt("sold_count"),
                rs.getInt("available_stock"), rs.getString("review_status"), rs.getString("sale_status"),
                nullableTime(rs, "sale_begin_time"), nullableTime(rs, "sale_end_time"), rs.getLong("version"),
                rs.getTimestamp("update_time").toLocalDateTime()), afterId, limit + 1);
        boolean more = rows.size() > limit;
        List<DiscoveryProductSnapshot> items = more ? List.copyOf(rows.subList(0, limit)) : List.copyOf(rows);
        long next = items.isEmpty() ? afterId : items.getLast().productId();
        return new DiscoverySnapshotPage<>(items, next, more);
    }

    private static Long nullableLong(java.sql.ResultSet rs, String column) throws java.sql.SQLException {
        long value = rs.getLong(column);
        return rs.wasNull() ? null : value;
    }

    private static Integer nullableInteger(java.sql.ResultSet rs, String column) throws java.sql.SQLException {
        int value = rs.getInt(column);
        return rs.wasNull() ? null : value;
    }

    private static java.time.LocalDateTime nullableTime(java.sql.ResultSet rs, String column)
            throws java.sql.SQLException {
        var value = rs.getTimestamp(column);
        return value == null ? null : value.toLocalDateTime();
    }
}
