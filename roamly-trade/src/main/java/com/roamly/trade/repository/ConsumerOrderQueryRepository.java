package com.roamly.trade.repository;

import com.roamly.trade.result.PageResult;
import com.roamly.trade.vo.VoucherOrderVO;
import java.util.ArrayList;
import java.util.List;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDateTime;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** 消费者订单查询仅访问trade自有快照，商品筛选集合来自所有者已返回的ID。 */
@Repository
public class ConsumerOrderQueryRepository {
    private final JdbcTemplate jdbc;
    public ConsumerOrderQueryRepository(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    /** 订单不存在与其他消费者订单均返回空，不能先读取其他用户事实再校验归属。 */
    public VoucherOrderVO find(Long orderId, Long userId) {
        return jdbc.query("""
                SELECT id,user_id,shop_id,product_id,product_title,quantity,unit_price,total_amount,
                       merchant_subsidy_amount,platform_discount_amount,pay_amount,status,create_time,
                       pay_time,update_time,payment_expire_time,order_source,deal_channel,promoter_role,
                       promoter_name,content_address FROM voucher_order WHERE id=? AND user_id=?
                """,
                (row, index) -> snapshot(row), orderId, userId).stream().findFirst().orElse(null);
    }

    /** 仅读取已确认归属的订单内用户券，保持原序号顺序且不触发自动过期。 */
    public List<OrderVoucher> vouchers(Long orderId) {
        return jdbc.query("""
                SELECT id,voucher_code,order_id,product_id,shop_id,status,valid_begin_time,expire_time,use_time
                FROM user_voucher WHERE order_id=? ORDER BY sequence_no ASC
                """, (row, index) -> new OrderVoucher(row.getString("id"), row.getString("voucher_code"),
                row.getString("order_id"), row.getString("product_id"), row.getString("shop_id"),
                row.getString("status"), time(row, "valid_begin_time"), time(row, "expire_time"),
                time(row, "use_time")), orderId);
    }

    /** trade自有券事实，不携带二维码密钥或券码摘要。 */
    public record OrderVoucher(String id, String code, String orderId, String productId, String shopId,
            String status, LocalDateTime validFrom, LocalDateTime expireTime, LocalDateTime usedTime) {}

    /** 以商品ID游标有限读取候选集合，不能先对订单分页后再筛券型。 */
    public List<Long> candidates(Long userId, String status, long afterProductId) {
        var args = new ArrayList<Object>();
        String where = conditions(userId, status, null, args);
        args.add(afterProductId);
        return jdbc.queryForList("SELECT DISTINCT product_id FROM voucher_order" + where
                + " AND product_id>? ORDER BY product_id LIMIT 100", Long.class, args.toArray());
    }

    /** 所有过滤都先于COUNT与分页，空匹配集合直接返回真实空页。 */
    public PageResult<VoucherOrderVO> list(Long userId, String status, List<Long> matchingIds, int page, int size) {
        if (matchingIds != null && matchingIds.isEmpty()) return new PageResult<>(List.of(), page, size, 0);
        var args = new ArrayList<Object>();
        String where = conditions(userId, status, matchingIds, args);
        Long total = jdbc.queryForObject("SELECT COUNT(*) FROM voucher_order" + where, Long.class, args.toArray());
        long count = total == null ? 0 : total;
        long offset = ((long) page - 1) * size;
        if (offset >= count) return new PageResult<>(List.of(), page, size, count);
        args.add(size); args.add(offset);
        var items = jdbc.query("""
                SELECT id,user_id,shop_id,product_id,product_title,quantity,unit_price,total_amount,
                       merchant_subsidy_amount,platform_discount_amount,pay_amount,status,create_time,
                       pay_time,update_time,payment_expire_time,order_source,deal_channel,promoter_role,
                       promoter_name,content_address FROM voucher_order
                """ + where + " ORDER BY create_time DESC,id DESC LIMIT ? OFFSET ?",
                (row, index) -> snapshot(row), args.toArray());
        return new PageResult<>(items, page, size, count);
    }

    private String conditions(Long userId, String status, List<Long> matchingIds, List<Object> args) {
        args.add(userId);
        String where = " WHERE user_id=?";
        if ("REFUNDING".equals(status)) {
            where += " AND (after_sale_status<>'NONE' OR status IN ('REFUNDING','REFUNDED'))";
        } else if (status != null) {
            where += " AND status=?"; args.add(status);
        }
        if (matchingIds != null) {
            // JSON_TABLE只展开参数ID集合，不读取product库，也不创建可写投影或临时业务表。
            where += " AND product_id IN (SELECT selected.product_id FROM JSON_TABLE(?, '$[*]' "
                    + "COLUMNS(product_id BIGINT PATH '$')) AS selected)";
            args.add(matchingIds.stream().map(String::valueOf)
                    .collect(java.util.stream.Collectors.joining(",", "[", "]")));
        }
        return where;
    }

    private VoucherOrderVO snapshot(ResultSet row) throws SQLException {
        String status = row.getString("status");
        if (status == null) status = "PENDING_PAYMENT";
        Integer quantity = row.getObject("quantity", Integer.class);
        return new VoucherOrderVO(row.getString("id"), row.getString("id"), row.getString("user_id"),
                row.getString("shop_id"), row.getString("product_id"), row.getString("product_title"),
                quantity == null ? 1 : quantity, row.getObject("unit_price", Long.class), row.getObject("total_amount", Long.class),
                zero(row.getObject("merchant_subsidy_amount", Long.class)), zero(row.getObject("platform_discount_amount", Long.class)),
                row.getObject("pay_amount", Long.class), status, time(row, "create_time"), time(row, "pay_time"),
                "CANCELED".equals(status) ? time(row, "update_time") : null, time(row, "payment_expire_time"),
                null, null, null, row.getString("order_source"), row.getString("deal_channel"),
                row.getString("promoter_role"), row.getString("promoter_name"), row.getString("content_address"));
    }
    private long zero(Long amount) { return amount == null ? 0 : amount; }
    private LocalDateTime time(ResultSet row, String name) throws SQLException {
        var value = row.getTimestamp(name);
        return value == null ? null : value.toLocalDateTime();
    }
}
