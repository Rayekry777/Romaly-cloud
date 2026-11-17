package com.roamly.discovery.repository;

import com.roamly.api.discovery.DiscoveryProductSnapshot;
import com.roamly.api.discovery.DiscoveryShopSnapshot;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/** Restartable, fenced writer for discovery-owned display projections. */
@Repository
public class DiscoveryBootstrapRepository {
    public static final String SHOP_PROJECTION = "shop-discovery";
    public static final String PRODUCT_PROJECTION = "product-discovery";
    public static final String MERCHANT = "roamly-merchant";
    public static final String PRODUCT = "roamly-product";
    private final JdbcTemplate jdbc;

    public DiscoveryBootstrapRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** Starts a new calibration only after the previous one completed; otherwise returns its resume cursor. */
    @Transactional
    public Run open(String projection, String source) {
        String candidate = UUID.randomUUID().toString();
        jdbc.update("""
                INSERT INTO discovery_projection_checkpoint
                    (projection_name,source_service,run_id,cursor_id,run_state,started_at,completed_at)
                VALUES (?,?,?,0,'RUNNING',CURRENT_TIMESTAMP(6),NULL)
                ON DUPLICATE KEY UPDATE
                  run_id=IF(run_state='COMPLETE',VALUES(run_id),run_id),
                  cursor_id=IF(run_state='COMPLETE',0,cursor_id),
                  started_at=IF(run_state='COMPLETE',VALUES(started_at),started_at),
                  completed_at=IF(run_state='COMPLETE',NULL,completed_at),
                  run_state='RUNNING'
                """, projection, source, candidate);
        return jdbc.queryForObject("""
                SELECT run_id,cursor_id,started_at FROM discovery_projection_checkpoint
                 WHERE projection_name=? AND source_service=? AND run_state='RUNNING'
                """, (rs, row) -> new Run(rs.getString("run_id"), rs.getLong("cursor_id"),
                rs.getTimestamp("started_at").toLocalDateTime()), projection, source);
    }

    /** 在一个本地事务内应用门店页并以CAS推进断点。 */
    @Transactional
    public void applyShops(Run run, List<DiscoveryShopSnapshot> snapshots, long nextCursor) {
        for (DiscoveryShopSnapshot value : snapshots) {
            jdbc.update("""
                    INSERT INTO shop_discovery_projection
                      (shop_id,name,type_id,category_id,category_name,type_name,city_code,district_code,
                       images,area,address,longitude,latitude,avg_price,sold,comments,score,open_hours,status,
                       aggregate_version,occurred_at,projected_at,bootstrap_run_id)
                    VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,CURRENT_TIMESTAMP(6),?)
                    ON DUPLICATE KEY UPDATE
                      name=IF(VALUES(aggregate_version)>aggregate_version OR
                        (VALUES(aggregate_version)=aggregate_version AND VALUES(occurred_at)>=occurred_at),VALUES(name),name),
                      type_id=IF(VALUES(aggregate_version)>aggregate_version OR
                        (VALUES(aggregate_version)=aggregate_version AND VALUES(occurred_at)>=occurred_at),VALUES(type_id),type_id),
                      category_id=IF(VALUES(aggregate_version)>aggregate_version OR
                        (VALUES(aggregate_version)=aggregate_version AND VALUES(occurred_at)>=occurred_at),VALUES(category_id),category_id),
                      category_name=IF(VALUES(aggregate_version)>aggregate_version OR
                        (VALUES(aggregate_version)=aggregate_version AND VALUES(occurred_at)>=occurred_at),VALUES(category_name),category_name),
                      type_name=IF(VALUES(aggregate_version)>aggregate_version OR
                        (VALUES(aggregate_version)=aggregate_version AND VALUES(occurred_at)>=occurred_at),VALUES(type_name),type_name),
                      city_code=IF(VALUES(aggregate_version)>aggregate_version OR
                        (VALUES(aggregate_version)=aggregate_version AND VALUES(occurred_at)>=occurred_at),VALUES(city_code),city_code),
                      district_code=IF(VALUES(aggregate_version)>aggregate_version OR
                        (VALUES(aggregate_version)=aggregate_version AND VALUES(occurred_at)>=occurred_at),VALUES(district_code),district_code),
                      images=IF(VALUES(aggregate_version)>aggregate_version OR
                        (VALUES(aggregate_version)=aggregate_version AND VALUES(occurred_at)>=occurred_at),VALUES(images),images),
                      area=IF(VALUES(aggregate_version)>aggregate_version OR
                        (VALUES(aggregate_version)=aggregate_version AND VALUES(occurred_at)>=occurred_at),VALUES(area),area),
                      address=IF(VALUES(aggregate_version)>aggregate_version OR
                        (VALUES(aggregate_version)=aggregate_version AND VALUES(occurred_at)>=occurred_at),VALUES(address),address),
                      longitude=IF(VALUES(aggregate_version)>aggregate_version OR
                        (VALUES(aggregate_version)=aggregate_version AND VALUES(occurred_at)>=occurred_at),VALUES(longitude),longitude),
                      latitude=IF(VALUES(aggregate_version)>aggregate_version OR
                        (VALUES(aggregate_version)=aggregate_version AND VALUES(occurred_at)>=occurred_at),VALUES(latitude),latitude),
                      avg_price=IF(VALUES(aggregate_version)>aggregate_version OR
                        (VALUES(aggregate_version)=aggregate_version AND VALUES(occurred_at)>=occurred_at),VALUES(avg_price),avg_price),
                      sold=IF(VALUES(aggregate_version)>aggregate_version OR
                        (VALUES(aggregate_version)=aggregate_version AND VALUES(occurred_at)>=occurred_at),VALUES(sold),sold),
                      comments=IF(VALUES(aggregate_version)>aggregate_version OR
                        (VALUES(aggregate_version)=aggregate_version AND VALUES(occurred_at)>=occurred_at),VALUES(comments),comments),
                      score=IF(VALUES(aggregate_version)>aggregate_version OR
                        (VALUES(aggregate_version)=aggregate_version AND VALUES(occurred_at)>=occurred_at),VALUES(score),score),
                      open_hours=IF(VALUES(aggregate_version)>aggregate_version OR
                        (VALUES(aggregate_version)=aggregate_version AND VALUES(occurred_at)>=occurred_at),VALUES(open_hours),open_hours),
                      status=IF(VALUES(aggregate_version)>aggregate_version OR
                        (VALUES(aggregate_version)=aggregate_version AND VALUES(occurred_at)>=occurred_at),VALUES(status),status),
                      occurred_at=IF(VALUES(aggregate_version)>aggregate_version OR
                        (VALUES(aggregate_version)=aggregate_version AND VALUES(occurred_at)>=occurred_at),VALUES(occurred_at),occurred_at),
                      projected_at=IF(VALUES(aggregate_version)>aggregate_version OR
                        (VALUES(aggregate_version)=aggregate_version AND VALUES(occurred_at)>=occurred_at),VALUES(projected_at),projected_at),
                      aggregate_version=GREATEST(aggregate_version,VALUES(aggregate_version)),
                      bootstrap_run_id=VALUES(bootstrap_run_id)
                    """, value.shopId(), value.name(), value.typeId(), value.categoryId(), value.categoryName(),
                    value.typeName(), value.cityCode(), value.districtCode(), value.images(), value.area(),
                    value.address(), value.longitude(), value.latitude(), value.avgPrice(), value.sold(),
                    value.comments(), value.score(), value.openHours(), value.status(), value.aggregateVersion(),
                    value.occurredAt(), run.runId());
        }
        advance(SHOP_PROJECTION, MERCHANT, run, nextCursor);
    }

    /** 在一个本地事务内应用商品页并以CAS推进断点。 */
    @Transactional
    public void applyProducts(Run run, List<DiscoveryProductSnapshot> snapshots, long nextCursor) {
        for (DiscoveryProductSnapshot value : snapshots) {
            jdbc.update("""
                    INSERT INTO product_discovery_projection
                      (product_id,shop_id,title,sub_title,product_type,price_amount,market_amount,total_use_count,
                       sold_count,available_stock,review_status,sale_status,sale_begin_time,sale_end_time,
                       aggregate_version,occurred_at,projected_at,bootstrap_run_id)
                    VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,CURRENT_TIMESTAMP(6),?)
                    ON DUPLICATE KEY UPDATE
                      shop_id=IF(VALUES(aggregate_version)>aggregate_version OR
                        (VALUES(aggregate_version)=aggregate_version AND VALUES(occurred_at)>=occurred_at),VALUES(shop_id),shop_id),
                      title=IF(VALUES(aggregate_version)>aggregate_version OR
                        (VALUES(aggregate_version)=aggregate_version AND VALUES(occurred_at)>=occurred_at),VALUES(title),title),
                      sub_title=IF(VALUES(aggregate_version)>aggregate_version OR
                        (VALUES(aggregate_version)=aggregate_version AND VALUES(occurred_at)>=occurred_at),VALUES(sub_title),sub_title),
                      product_type=IF(VALUES(aggregate_version)>aggregate_version OR
                        (VALUES(aggregate_version)=aggregate_version AND VALUES(occurred_at)>=occurred_at),VALUES(product_type),product_type),
                      price_amount=IF(VALUES(aggregate_version)>aggregate_version OR
                        (VALUES(aggregate_version)=aggregate_version AND VALUES(occurred_at)>=occurred_at),VALUES(price_amount),price_amount),
                      market_amount=IF(VALUES(aggregate_version)>aggregate_version OR
                        (VALUES(aggregate_version)=aggregate_version AND VALUES(occurred_at)>=occurred_at),VALUES(market_amount),market_amount),
                      total_use_count=IF(VALUES(aggregate_version)>aggregate_version OR
                        (VALUES(aggregate_version)=aggregate_version AND VALUES(occurred_at)>=occurred_at),VALUES(total_use_count),total_use_count),
                      sold_count=IF(VALUES(aggregate_version)>aggregate_version OR
                        (VALUES(aggregate_version)=aggregate_version AND VALUES(occurred_at)>=occurred_at),VALUES(sold_count),sold_count),
                      available_stock=IF(VALUES(aggregate_version)>aggregate_version OR
                        (VALUES(aggregate_version)=aggregate_version AND VALUES(occurred_at)>=occurred_at),VALUES(available_stock),available_stock),
                      review_status=IF(VALUES(aggregate_version)>aggregate_version OR
                        (VALUES(aggregate_version)=aggregate_version AND VALUES(occurred_at)>=occurred_at),VALUES(review_status),review_status),
                      sale_status=IF(VALUES(aggregate_version)>aggregate_version OR
                        (VALUES(aggregate_version)=aggregate_version AND VALUES(occurred_at)>=occurred_at),VALUES(sale_status),sale_status),
                      sale_begin_time=IF(VALUES(aggregate_version)>aggregate_version OR
                        (VALUES(aggregate_version)=aggregate_version AND VALUES(occurred_at)>=occurred_at),VALUES(sale_begin_time),sale_begin_time),
                      sale_end_time=IF(VALUES(aggregate_version)>aggregate_version OR
                        (VALUES(aggregate_version)=aggregate_version AND VALUES(occurred_at)>=occurred_at),VALUES(sale_end_time),sale_end_time),
                      occurred_at=IF(VALUES(aggregate_version)>aggregate_version OR
                        (VALUES(aggregate_version)=aggregate_version AND VALUES(occurred_at)>=occurred_at),VALUES(occurred_at),occurred_at),
                      projected_at=IF(VALUES(aggregate_version)>aggregate_version OR
                        (VALUES(aggregate_version)=aggregate_version AND VALUES(occurred_at)>=occurred_at),VALUES(projected_at),projected_at),
                      aggregate_version=GREATEST(aggregate_version,VALUES(aggregate_version)),
                      bootstrap_run_id=VALUES(bootstrap_run_id)
                    """, value.productId(), value.shopId(), value.title(), value.subTitle(), value.productType(),
                    value.priceAmount(), value.marketAmount(), value.totalUseCount(), value.soldCount(),
                    value.availableStock(), value.reviewStatus(), value.saleStatus(), value.saleBeginTime(),
                    value.saleEndTime(), value.aggregateVersion(), value.occurredAt(), run.runId());
        }
        advance(PRODUCT_PROJECTION, PRODUCT, run, nextCursor);
    }

    /** 完成门店轮次，并仅清理本轮开始前且权威源已不存在的旧投影。 */
    @Transactional
    public int completeShops(Run run) {
        fence(SHOP_PROJECTION, MERCHANT, run);
        int deleted = jdbc.update("""
                DELETE FROM shop_discovery_projection
                 WHERE (bootstrap_run_id IS NULL OR bootstrap_run_id<>?) AND projected_at<?
                """, run.runId(), run.startedAt());
        complete(SHOP_PROJECTION, MERCHANT, run);
        return deleted;
    }

    /** 完成商品轮次，并仅清理本轮开始前且权威源已不存在的旧投影。 */
    @Transactional
    public int completeProducts(Run run) {
        fence(PRODUCT_PROJECTION, PRODUCT, run);
        int deleted = jdbc.update("""
                DELETE FROM product_discovery_projection
                 WHERE (bootstrap_run_id IS NULL OR bootstrap_run_id<>?) AND projected_at<?
                """, run.runId(), run.startedAt());
        complete(PRODUCT_PROJECTION, PRODUCT, run);
        return deleted;
    }

    private void advance(String projection, String source, Run run, long cursor) {
        int updated = jdbc.update("""
                UPDATE discovery_projection_checkpoint SET cursor_id=?,updated_at=CURRENT_TIMESTAMP(6)
                 WHERE projection_name=? AND source_service=? AND run_id=? AND run_state='RUNNING'
                   AND cursor_id=?
                """, cursor, projection, source, run.runId(), run.cursor());
        if (updated != 1) throw new IllegalStateException("stale discovery bootstrap lease");
    }

    private void fence(String projection, String source, Run run) {
        List<Long> cursors = jdbc.query("""
                SELECT cursor_id FROM discovery_projection_checkpoint
                 WHERE projection_name=? AND source_service=? AND run_id=? AND run_state='RUNNING'
                   AND cursor_id=? FOR UPDATE
                """, (rs, row) -> rs.getLong("cursor_id"),
                projection, source, run.runId(), run.cursor());
        if (cursors.size() != 1) throw new IllegalStateException("stale discovery bootstrap lease");
    }

    private void complete(String projection, String source, Run run) {
        int updated = jdbc.update("""
                UPDATE discovery_projection_checkpoint
                   SET run_state='COMPLETE',completed_at=CURRENT_TIMESTAMP(6),updated_at=CURRENT_TIMESTAMP(6)
                 WHERE projection_name=? AND source_service=? AND run_id=? AND run_state='RUNNING'
                """, projection, source, run.runId());
        if (updated != 1) throw new IllegalStateException("stale discovery bootstrap lease");
    }

    public record Run(String runId, long cursor, LocalDateTime startedAt) {
        public Run advance(long nextCursor) { return new Run(runId, nextCursor, startedAt); }
    }
}
