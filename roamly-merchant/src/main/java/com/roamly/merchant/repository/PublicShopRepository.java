package com.roamly.merchant.repository;

import com.roamly.merchant.vo.ShopVO;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** 只读取merchant本库的公开门店事实，跨域商品关系由权威接口提供。 */
@Repository
public class PublicShopRepository {
    private static final String COLUMNS = "s.id,s.name,s.type_id,s.images,s.area,s.address,s.x,s.y,s.avg_price,s.sold,s.comments,s.score,s.open_hours";
    public record Filter(String cityCode, Long typeId, String keyword, Long shopId) {}
    private final JdbcTemplate jdbc;

    public PublicShopRepository(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    /** 核对城市当前开放状态。 */
    public boolean cityEnabled(String code) {
        Long count = jdbc.queryForObject("SELECT COUNT(*) FROM city WHERE code=? AND status=1", Long.class, code);
        return count != null && count > 0;
    }

    /** 停用与不存在门店均不向公开接口返回。 */
    public ShopVO findActive(Long id) {
        var rows = jdbc.query("SELECT " + COLUMNS + ",NULL AS distance FROM shop s WHERE s.id=? AND s.status='ACTIVE'",
                (rs, index) -> snapshot(rs), id);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    /** 总数与分页使用同一组完整筛选条件。 */
    public long count(Filter filter) {
        var args = new ArrayList<Object>();
        Long count = jdbc.queryForObject("SELECT COUNT(*) FROM shop s" + predicate(filter, args), Long.class, args.toArray());
        return count == null ? 0 : count;
    }

    /** 在数据库完成筛选和稳定排序后分页，定位距离保留MySQL原算法。 */
    public List<ShopVO> page(Filter filter, String sort, Double longitude, Double latitude, long offset, int size) {
        var args = new ArrayList<Object>();
        String distance = "NULL";
        if (longitude != null && latitude != null) {
            distance = "ST_Distance_Sphere(POINT(s.x,s.y),POINT(?,?))";
            args.add(longitude); args.add(latitude);
        }
        String where = predicate(filter, args);
        String order = switch (sort) {
            case "DISTANCE" -> "distance ASC,s.id ASC";
            case "SCORE" -> "s.score DESC,s.id ASC";
            case "POPULAR" -> "s.sold DESC,s.comments DESC,s.id ASC";
            default -> throw new IllegalArgumentException("Unsupported shop sort");
        };
        args.add(size); args.add(offset);
        return jdbc.query("SELECT " + COLUMNS + "," + distance + " AS distance FROM shop s" + where
                + " ORDER BY " + order + " LIMIT ? OFFSET ?", (rs, index) -> snapshot(rs), args.toArray());
    }

    private static String predicate(Filter filter, List<Object> args) {
        var sql = new StringBuilder(" WHERE s.status='ACTIVE' AND s.city_code=?");
        args.add(filter.cityCode());
        if (filter.typeId() != null) { sql.append(" AND s.type_id=?"); args.add(filter.typeId()); }
        if (filter.keyword() != null) { sql.append(" AND s.name LIKE CONCAT('%',?,'%')"); args.add(filter.keyword()); }
        if (filter.shopId() != null) { sql.append(" AND s.id=?"); args.add(filter.shopId()); }
        return sql.toString();
    }

    static ShopVO snapshot(ResultSet rs) throws SQLException {
        return new ShopVO(rs.getString("id"), rs.getString("name"), rs.getString("type_id"),
                rs.getString("images"), rs.getString("area"), rs.getString("address"),
                rs.getObject("x", Double.class), rs.getObject("y", Double.class), rs.getObject("avg_price", Long.class),
                rs.getObject("sold", Integer.class), rs.getObject("comments", Integer.class),
                rs.getObject("score", Integer.class), rs.getString("open_hours"), rs.getObject("distance", Double.class));
    }
}
