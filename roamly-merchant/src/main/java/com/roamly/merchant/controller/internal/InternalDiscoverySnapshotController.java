package com.roamly.merchant.controller.internal;

import com.roamly.api.discovery.DiscoveryShopSnapshot;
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

/** Keyset-paged merchant authority snapshot used only to rebuild discovery display data. */
@RestController
@Validated
@SecurityRequirement(name = "ServiceIdentity")
public class InternalDiscoverySnapshotController {
    private final JdbcTemplate jdbc;

    public InternalDiscoverySnapshotController(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @GetMapping("/internal/v1/discovery/bootstrap/shops")
    @Operation(summary = "读取店铺发现权威快照",
            operationId = "InternalDiscoverySnapshotController_shops")
    public DiscoverySnapshotPage<DiscoveryShopSnapshot> shops(
            @RequestParam(defaultValue = "0") @Min(0) long afterId,
            @RequestParam(defaultValue = "200") @Min(1) @Max(500) int limit) {
        List<DiscoveryShopSnapshot> rows = jdbc.query("""
                SELECT s.id,s.name,s.type_id,root.id category_id,root.name category_name,t.name type_name,
                       s.city_code,s.district_code,s.images,s.area,s.address,s.x,s.y,s.avg_price,s.sold,
                       s.comments,s.score,s.open_hours,s.status,s.discovery_version,
                       COALESCE(s.update_time,s.create_time) occurred_at
                  FROM shop s JOIN shop_type t ON t.id=s.type_id JOIN shop_type root ON root.id=t.parent_id
                 WHERE s.id>? AND root.id IN (1,2) ORDER BY s.id ASC LIMIT ?
                """, (rs, row) -> new DiscoveryShopSnapshot(rs.getLong("id"), rs.getString("name"),
                rs.getLong("type_id"), rs.getLong("category_id"), rs.getString("category_name"),
                rs.getString("type_name"), rs.getString("city_code"), rs.getString("district_code"),
                rs.getString("images"), rs.getString("area"), rs.getString("address"), rs.getDouble("x"),
                rs.getDouble("y"), nullableLong(rs, "avg_price"), rs.getInt("sold"), rs.getInt("comments"),
                rs.getInt("score"), rs.getString("open_hours"), rs.getString("status"),
                rs.getLong("discovery_version"),
                rs.getTimestamp("occurred_at").toLocalDateTime()), afterId, limit + 1);
        boolean more = rows.size() > limit;
        List<DiscoveryShopSnapshot> items = more ? List.copyOf(rows.subList(0, limit)) : List.copyOf(rows);
        long next = items.isEmpty() ? afterId : items.getLast().shopId();
        return new DiscoverySnapshotPage<>(items, next, more);
    }

    private static Long nullableLong(java.sql.ResultSet rs, String column) throws java.sql.SQLException {
        long value = rs.getLong(column);
        return rs.wasNull() ? null : value;
    }
}
