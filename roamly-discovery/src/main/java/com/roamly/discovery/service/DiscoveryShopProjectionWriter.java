package com.roamly.discovery.service;

import com.roamly.api.discovery.DiscoveryShopSnapshot;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** 将已提交门店完整快照写入discovery自有投影。 */
@Repository
public class DiscoveryShopProjectionWriter {
    private final JdbcTemplate jdbc;

    public DiscoveryShopProjectionWriter(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** 只允许更高版本或同版本不早于现值的事件覆盖投影。 */
    public void apply(DiscoveryShopSnapshot value) {
        jdbc.update("""
                INSERT INTO shop_discovery_projection
                  (shop_id,name,type_id,category_id,category_name,type_name,city_code,district_code,
                   images,area,address,longitude,latitude,avg_price,sold,comments,score,open_hours,status,
                   aggregate_version,occurred_at,projected_at,bootstrap_run_id)
                VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,CURRENT_TIMESTAMP(6),NULL)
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
                    (VALUES(aggregate_version)=aggregate_version AND VALUES(occurred_at)>=occurred_at),CURRENT_TIMESTAMP(6),projected_at),
                  aggregate_version=GREATEST(aggregate_version,VALUES(aggregate_version))
                """, value.shopId(), value.name(), value.typeId(), value.categoryId(), value.categoryName(),
                value.typeName(), value.cityCode(), value.districtCode(), value.images(), value.area(),
                value.address(), value.longitude(), value.latitude(), value.avgPrice(), value.sold(),
                value.comments(), value.score(), value.openHours(), value.status(), value.aggregateVersion(),
                value.occurredAt());
    }
}
