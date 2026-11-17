package com.roamly.trade.repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.util.Collections;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** 商户退款只读能力仅访问trade自有订单与用户券事实。 */
@Repository
public class TradeRefundReadRepository {
    private final JdbcTemplate jdbc;

    public TradeRefundReadRepository(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    /** 无锁读取消费者自有券所属订单；订单归属字段在发券后不可变。 */
    public Long findConsumerVoucherOrder(long userId, long voucherId) {
        List<Long> rows = jdbc.query("SELECT order_id FROM user_voucher WHERE id=? AND user_id=?",
                (rs, row) -> rs.getLong("order_id"), voucherId, userId);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    /** 按本店和订单ID查询候选订单，不返回用户资料。 */
    public Order findOrder(long shopId, long orderId) {
        List<Order> rows = jdbc.query("""
                SELECT id,shop_id,product_id,product_title,status,quantity,pay_amount
                  FROM voucher_order WHERE id=? AND shop_id=?
                """, (rs, row) -> order(rs), orderId, shopId);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    /** 完整券码HMAC只在指定门店内解析。 */
    public VoucherLocator findVoucher(long shopId, String codeHash) {
        List<VoucherLocator> rows = jdbc.query("""
                SELECT id,order_id FROM user_voucher WHERE shop_id=? AND voucher_code_hmac=?
                """, (rs, row) -> new VoucherLocator(rs.getLong("id"), rs.getLong("order_id")),
                shopId, codeHash);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    /** 按发券序号和ID稳定返回订单的全部本店券。 */
    public List<Voucher> findVouchers(long shopId, long orderId) {
        return jdbc.query("""
                SELECT id,product_id,sequence_no,voucher_code_last4,status,expire_time
                  FROM user_voucher WHERE order_id=? AND shop_id=? ORDER BY sequence_no,id
                """, (rs, row) -> new Voucher(rs.getLong("id"), rs.getLong("product_id"),
                rs.getObject("sequence_no", Integer.class), rs.getString("voucher_code_last4"),
                rs.getString("status"), time(rs, "expire_time")), orderId, shopId);
    }

    /** 一次读取至多100个订单的商品引用。 */
    public List<OrderReference> findOrderReferences(List<Long> orderIds) {
        if (orderIds.isEmpty()) return List.of();
        String placeholders = String.join(",", Collections.nCopies(orderIds.size(), "?"));
        return jdbc.query("SELECT id,product_id FROM voucher_order WHERE id IN ("
                        + placeholders + ") ORDER BY id",
                (rs, row) -> new OrderReference(rs.getLong("id"), rs.getLong("product_id")),
                orderIds.toArray());
    }

    private Order order(ResultSet rs) throws SQLException {
        return new Order(rs.getLong("id"), rs.getLong("shop_id"), rs.getLong("product_id"),
                rs.getString("product_title"), rs.getString("status"),
                rs.getObject("quantity", Integer.class), rs.getObject("pay_amount", Long.class));
    }

    private LocalDateTime time(ResultSet rs, String field) throws SQLException {
        var value = rs.getTimestamp(field);
        return value == null ? null : value.toLocalDateTime();
    }

    /** 退款候选订单的历史交易快照。 */
    public record Order(long id, long shopId, long productId, String productTitle,
            String status, Integer quantity, Long payAmount) {}
    /** 券码定位结果。 */
    public record VoucherLocator(long id, long orderId) {}
    /** 候选券的最小履约事实。 */
    public record Voucher(long id, long productId, Integer sequenceNo, String last4,
            String status, LocalDateTime expireTime) {}
    /** 订单到商品的受控引用。 */
    public record OrderReference(long orderId, long productId) {}
}
