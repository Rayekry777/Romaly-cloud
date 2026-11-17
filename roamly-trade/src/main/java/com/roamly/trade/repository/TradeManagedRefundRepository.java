package com.roamly.trade.repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** 管理来源退款预占只访问trade自有订单、券与成功核销事实。 */
@Repository
public class TradeManagedRefundRepository {
    private final JdbcTemplate jdbc;

    /** 创建只访问trade数据库的管理退款仓储。 */
    public TradeManagedRefundRepository(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    /** 先锁订单，固定与其他退款事务一致的锁顺序。 */
    public Order lockOrder(long orderId) {
        List<Order> rows = jdbc.query("""
                SELECT id,user_id,shop_id,product_title,status,after_sale_status,
                       pay_amount,quantity
                  FROM voucher_order WHERE id=? FOR UPDATE
                """, (rs, row) -> new Order(rs.getLong("id"), rs.getLong("user_id"),
                nullableLong(rs, "shop_id"), rs.getString("product_title"),
                rs.getString("status"), rs.getString("after_sale_status"),
                nullableLong(rs, "pay_amount"), rs.getObject("quantity", Integer.class)), orderId);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    /** 调用方按ID升序逐券加锁，返回资格与金额快照所需字段。 */
    public Voucher lockVoucher(long voucherId) {
        List<Voucher> rows = jdbc.query("""
                SELECT id,user_id,order_id,sequence_no,product_id,shop_id,status,expire_time,
                       sale_amount,customer_paid_amount,platform_discount_amount,
                       merchant_subsidy_amount
                  FROM user_voucher WHERE id=? FOR UPDATE
                """, (rs, row) -> voucher(rs), voucherId);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    /** 批量读取每张券最近一条成功核销，撤销或更早记录不得覆盖。 */
    public Map<Long, Redemption> findLatestSuccessfulRedemptions(List<Long> voucherIds) {
        if (voucherIds.isEmpty()) return Map.of();
        String placeholders = String.join(",", Collections.nCopies(voucherIds.size(), "?"));
        List<Redemption> rows = jdbc.query("""
                SELECT voucher_id,service_fee_amount,estimated_income_amount
                  FROM (SELECT voucher_id,service_fee_amount,estimated_income_amount,
                               ROW_NUMBER() OVER (PARTITION BY voucher_id
                                   ORDER BY redeemed_time DESC,id DESC) AS row_no
                          FROM voucher_redemption
                         WHERE status='SUCCEEDED' AND voucher_id IN (%s)) ranked
                 WHERE row_no=1
                """.formatted(placeholders), (rs, row) -> new Redemption(
                rs.getLong("voucher_id"), rs.getLong("service_fee_amount"),
                rs.getLong("estimated_income_amount")), voucherIds.toArray());
        Map<Long, Redemption> result = new LinkedHashMap<>();
        rows.forEach(row -> result.put(row.voucherId(), row));
        return Map.copyOf(result);
    }

    /** 仅允许未使用或已核销券进入管理来源退款预占。 */
    public int markRefunding(long voucherId, LocalDateTime now) {
        return jdbc.update("""
                UPDATE user_voucher SET status='REFUNDING',update_time=?
                 WHERE id=? AND status IN ('UNUSED','USED')
                """, now, voucherId);
    }

    /** 按是否含已使用券写入原单体的待审或退款中订单状态。 */
    public int markOrderRefunding(long orderId, boolean requiresReview, LocalDateTime now) {
        return jdbc.update("""
                UPDATE voucher_order SET after_sale_status=?,update_time=?
                 WHERE id=? AND status='PAID'
                """, requiresReview ? "UNDER_REVIEW" : "REFUNDING", now, orderId);
    }

    private Voucher voucher(ResultSet rs) throws SQLException {
        var expiry = rs.getTimestamp("expire_time");
        return new Voucher(rs.getLong("id"), rs.getLong("user_id"), rs.getLong("order_id"),
                rs.getObject("sequence_no", Integer.class), rs.getLong("product_id"),
                rs.getLong("shop_id"), rs.getString("status"),
                expiry == null ? null : expiry.toLocalDateTime(), nullableLong(rs, "sale_amount"),
                nullableLong(rs, "customer_paid_amount"),
                nullableLong(rs, "platform_discount_amount"),
                nullableLong(rs, "merchant_subsidy_amount"));
    }

    private Long nullableLong(ResultSet rs, String column) throws SQLException {
        return rs.getObject(column, Long.class);
    }

    /** 订单金额分摊与归属所需的最小权威事实。 */
    public record Order(long id, long userId, Long shopId, String productTitle, String status,
            String afterSaleStatus, Long payAmount, Integer quantity) {}

    /** 管理来源退款所需的一张券事实。 */
    public record Voucher(long id, long userId, long orderId, Integer sequenceNo,
            long productId, long shopId, String status, LocalDateTime expireTime,
            Long saleAmount, Long customerPaidAmount, Long platformDiscountAmount,
            Long merchantSubsidyAmount) {}

    /** 最近成功核销的资金快照。 */
    public record Redemption(long voucherId, long serviceFeeAmount,
            long estimatedIncomeAmount) {}
}
