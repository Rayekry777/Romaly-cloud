package com.roamly.merchant.event;

import com.roamly.api.discovery.DiscoveryShopSnapshot;
import com.roamly.api.event.DomainEvent;
import com.roamly.infrastructure.event.JdbcOutbox;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.PlatformTransactionManager;
import tools.jackson.databind.json.JsonMapper;

/** 在merchant业务事务内保存完整门店发现快照，不复用点评媒体恢复事件。 */
@Repository
public class MerchantDiscoveryEventStore {
    public static final String EVENT_TYPE = "ShopDiscoveryChanged";
    static final String TOPIC = "roamly.domain-event";
    private final JdbcTemplate jdbc;
    private final JdbcOutbox outbox;
    private final JsonMapper json = JsonMapper.builder().build();

    @Autowired
    public MerchantDiscoveryEventStore(JdbcTemplate jdbc, PlatformTransactionManager transactions) {
        this(jdbc, new JdbcOutbox(jdbc, transactions));
    }

    MerchantDiscoveryEventStore(JdbcTemplate jdbc, JdbcOutbox outbox) {
        this.jdbc = jdbc;
        this.outbox = outbox;
    }

    /** 查询事务内最新门店事实并以独立发现版本追加完整快照。 */
    public void appendShopChanged(Long shopId, String traceId) {
        DiscoveryShopSnapshot snapshot = snapshot(shopId);
        String eventId = UUID.randomUUID().toString();
        String stableTraceId = traceId == null || traceId.isBlank() ? eventId : traceId;
        outbox.append(new DomainEvent(eventId, EVENT_TYPE, "Shop", shopId.toString(),
                snapshot.aggregateVersion(), Instant.now(), stableTraceId, "roamly-merchant",
                json.valueToTree(snapshot)), TOPIC, null);
    }

    private DiscoveryShopSnapshot snapshot(Long shopId) {
        List<DiscoveryShopSnapshot> values = jdbc.query("""
                SELECT s.id,s.name,s.type_id,root.id category_id,root.name category_name,t.name type_name,
                       s.city_code,s.district_code,s.images,s.area,s.address,s.x,s.y,s.avg_price,s.sold,
                       s.comments,s.score,s.open_hours,s.status,s.discovery_version,
                       COALESCE(s.update_time,s.create_time) occurred_at
                  FROM shop s JOIN shop_type t ON t.id=s.type_id JOIN shop_type root ON root.id=t.parent_id
                 WHERE s.id=? AND root.id IN (1,2)
                """, (rs, row) -> new DiscoveryShopSnapshot(rs.getLong("id"), rs.getString("name"),
                rs.getLong("type_id"), rs.getLong("category_id"), rs.getString("category_name"),
                rs.getString("type_name"), rs.getString("city_code"), rs.getString("district_code"),
                rs.getString("images"), rs.getString("area"), rs.getString("address"), rs.getDouble("x"),
                rs.getDouble("y"), nullableLong(rs, "avg_price"), rs.getInt("sold"), rs.getInt("comments"),
                rs.getInt("score"), rs.getString("open_hours"), rs.getString("status"),
                rs.getLong("discovery_version"), rs.getTimestamp("occurred_at").toLocalDateTime()), shopId);
        if (values.size() != 1) {
            throw new IllegalStateException("门店发现快照缺失或分类边界无效");
        }
        return values.getFirst();
    }

    private static Long nullableLong(java.sql.ResultSet rs, String column) throws java.sql.SQLException {
        long value = rs.getLong(column);
        return rs.wasNull() ? null : value;
    }
}
