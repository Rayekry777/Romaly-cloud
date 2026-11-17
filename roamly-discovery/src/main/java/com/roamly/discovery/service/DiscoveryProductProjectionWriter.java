package com.roamly.discovery.service;

import com.roamly.api.discovery.DiscoveryProductSnapshot;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** Applies committed product display snapshots to discovery-owned projection rows. */
@Repository
public class DiscoveryProductProjectionWriter {
    private final JdbcTemplate jdbc;

    public DiscoveryProductProjectionWriter(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** Upserts only a newer version, or an equal version with a no-older occurrence time. */
    public void apply(DiscoveryProductSnapshot value) {
        jdbc.update("""
                INSERT INTO product_discovery_projection
                  (product_id,shop_id,title,sub_title,product_type,price_amount,market_amount,total_use_count,
                   sold_count,available_stock,review_status,sale_status,sale_begin_time,sale_end_time,
                   aggregate_version,occurred_at,projected_at,bootstrap_run_id)
                VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,CURRENT_TIMESTAMP(6),NULL)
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
                    (VALUES(aggregate_version)=aggregate_version AND VALUES(occurred_at)>=occurred_at),CURRENT_TIMESTAMP(6),projected_at),
                  aggregate_version=GREATEST(aggregate_version,VALUES(aggregate_version))
                """, value.productId(), value.shopId(), value.title(), value.subTitle(), value.productType(),
                value.priceAmount(), value.marketAmount(), value.totalUseCount(), value.soldCount(),
                value.availableStock(), value.reviewStatus(), value.saleStatus(), value.saleBeginTime(),
                value.saleEndTime(), value.aggregateVersion(), value.occurredAt());
    }
}
