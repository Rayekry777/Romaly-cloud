package com.roamly.discovery.repository;

import com.roamly.discovery.dto.DiscoveryQuery;
import com.roamly.discovery.dto.DiscoveryProjectionPage;
import com.roamly.discovery.dto.DiscoveryShopRow;
import com.roamly.discovery.dto.DiscoveryVoucherRow;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/** Reads discovery-owned projections only; no SQL references another service database. */
@Repository
public class DiscoveryProjectionRepository {
    private static final String ELIGIBLE = " p.review_status='APPROVED' AND p.sale_status='ON_SALE'"
            + " AND p.available_stock>0 AND (p.sale_begin_time IS NULL OR p.sale_begin_time<=:now)"
            + " AND (p.sale_end_time IS NULL OR p.sale_end_time>=:now) ";
    private final NamedParameterJdbcTemplate jdbc;

    public DiscoveryProjectionRepository(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** Keeps page, count and voucher candidates on one local database snapshot. */
    @Transactional(readOnly = true)
    public DiscoveryProjectionPage load(DiscoveryQuery query) {
        MapSqlParameterSource parameters = parameters(query);
        String boundary = boundary(query);
        List<DiscoveryShopRow> shops = jdbc.query(pageSql(query, boundary), parameters,
                DiscoveryProjectionRepository::shopRow);
        long total = jdbc.queryForObject("SELECT COUNT(*) FROM shop_discovery_projection s " + boundary,
                parameters, Long.class);
        if (shops.isEmpty()) {
            return new DiscoveryProjectionPage(List.of(), total, Map.of());
        }
        List<Long> shopIds = shops.stream().map(DiscoveryShopRow::id).toList();
        parameters.addValue("shopIds", shopIds);
        List<DiscoveryVoucherRow> vouchers = jdbc.query(voucherSql(query), parameters,
                DiscoveryProjectionRepository::voucherRow);
        Map<Long, List<DiscoveryVoucherRow>> byShop = new LinkedHashMap<>();
        for (DiscoveryVoucherRow voucher : vouchers) {
            byShop.computeIfAbsent(voucher.shopId(), ignored -> new ArrayList<>()).add(voucher);
        }
        byShop.replaceAll((ignored, value) -> List.copyOf(value));
        return new DiscoveryProjectionPage(List.copyOf(shops), total, Map.copyOf(byShop));
    }

    private static MapSqlParameterSource parameters(DiscoveryQuery query) {
        return new MapSqlParameterSource()
                .addValue("cityCode", query.cityCode())
                .addValue("categoryId", query.categoryId())
                .addValue("typeId", query.typeId())
                .addValue("keyword", query.keyword())
                .addValue("longitude", query.longitude())
                .addValue("latitude", query.latitude())
                .addValue("districtCode", query.districtCode())
                .addValue("offset", query.offset())
                .addValue("size", query.size())
                .addValue("now", query.now());
    }

    private static String boundary(DiscoveryQuery query) {
        StringBuilder sql = new StringBuilder(" WHERE s.status='ACTIVE' AND s.city_code=:cityCode")
                .append(" AND s.category_id=:categoryId");
        if (query.typeId() != null) {
            sql.append(" AND s.type_id=:typeId");
        }
        if (query.keyword() != null) {
            sql.append(" AND (s.name LIKE CONCAT('%',:keyword,'%') OR EXISTS (SELECT 1")
                    .append(" FROM product_discovery_projection p WHERE p.shop_id=s.shop_id AND")
                    .append(ELIGIBLE).append(" AND (p.title LIKE CONCAT('%',:keyword,'%')")
                    .append(" OR p.sub_title LIKE CONCAT('%',:keyword,'%'))))");
        }
        return sql.toString();
    }

    private static String pageSql(DiscoveryQuery query, String boundary) {
        String distance = query.longitude() == null ? "NULL"
                : "ST_Distance_Sphere(POINT(s.longitude,s.latitude),POINT(:longitude,:latitude))";
        String order = switch (query.sort()) {
            case "DISTANCE" -> "distance IS NULL, distance ASC, shop_id ASC";
            case "SALES" -> "total_sold DESC, shop_id ASC";
            case "SCORE" -> "score DESC, shop_id ASC";
            default -> "recommended_score DESC, shop_id ASC";
        };
        return "SELECT candidates.*,(100+100*LN(1+total_sold)"
                + "+20*((COALESCE(score,0)/10.0*COALESCE(comments,0)+35)/(COALESCE(comments,0)+10)))"
                + "*CASE WHEN :districtCode IS NOT NULL AND district_code=:districtCode THEN 1.15 ELSE 1 END"
                + "*CASE WHEN distance IS NOT NULL THEN 1/(1+distance/3000) ELSE 1 END AS recommended_score"
                + " FROM (SELECT s.*,COALESCE((SELECT SUM(all_products.sold_count)"
                + " FROM product_discovery_projection all_products WHERE all_products.shop_id=s.shop_id),0) total_sold,"
                + distance + " distance FROM shop_discovery_projection s" + boundary + ") candidates"
                + " ORDER BY " + order + " LIMIT :size OFFSET :offset";
    }

    static String voucherSql(DiscoveryQuery query) {
        String matched = "CASE WHEN :keyword IS NOT NULL AND (p.title LIKE CONCAT('%',:keyword,'%')"
                + " OR p.sub_title LIKE CONCAT('%',:keyword,'%')) THEN 1 ELSE 0 END";
        return "SELECT ranked.* FROM (SELECT p.product_id,p.shop_id,p.title,p.product_type,p.price_amount,"
                + "p.market_amount,p.total_use_count,p.sold_count,COUNT(*) OVER(PARTITION BY p.shop_id) available_count,"
                + matched + " keyword_matched,ROW_NUMBER() OVER(PARTITION BY p.shop_id ORDER BY "
                + matched + " DESC,p.sold_count DESC,p.price_amount ASC,p.product_id ASC) hot_rank,"
                + "ROW_NUMBER() OVER(PARTITION BY p.shop_id ORDER BY " + matched
                + " DESC,p.price_amount ASC,p.sold_count DESC,p.product_id ASC) cheap_rank"
                + " FROM product_discovery_projection p WHERE p.shop_id IN (:shopIds) AND" + ELIGIBLE
                + ") ranked WHERE hot_rank<=2 OR cheap_rank<=2";
    }

    private static DiscoveryShopRow shopRow(ResultSet rs, int rowNumber) throws SQLException {
        return new DiscoveryShopRow(rs.getLong("shop_id"), rs.getString("name"), rs.getLong("type_id"),
                rs.getLong("category_id"), rs.getString("category_name"), rs.getString("type_name"),
                rs.getString("images"), rs.getString("area"), rs.getString("address"),
                rs.getDouble("longitude"), rs.getDouble("latitude"), nullableLong(rs, "avg_price"),
                rs.getInt("sold"), rs.getInt("comments"), rs.getInt("score"), rs.getString("open_hours"),
                nullableDouble(rs, "distance"), rs.getLong("total_sold"));
    }

    private static DiscoveryVoucherRow voucherRow(ResultSet rs, int rowNumber) throws SQLException {
        return new DiscoveryVoucherRow(rs.getLong("product_id"), rs.getLong("shop_id"), rs.getString("title"),
                rs.getString("product_type"), nullableLong(rs, "price_amount"),
                nullableLong(rs, "market_amount"), nullableInteger(rs, "total_use_count"),
                nullableInteger(rs, "sold_count"), rs.getLong("available_count"),
                rs.getInt("keyword_matched") == 1);
    }

    private static Long nullableLong(ResultSet rs, String column) throws SQLException {
        long value = rs.getLong(column);
        return rs.wasNull() ? null : value;
    }

    private static Integer nullableInteger(ResultSet rs, String column) throws SQLException {
        int value = rs.getInt(column);
        return rs.wasNull() ? null : value;
    }

    private static Double nullableDouble(ResultSet rs, String column) throws SQLException {
        double value = rs.getDouble(column);
        return rs.wasNull() ? null : value;
    }
}
