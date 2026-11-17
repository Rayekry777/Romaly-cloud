package com.roamly.trade.repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** 退款预占只访问trade自有订单和用户券，并固定订单后锁券的顺序。 */
@Repository
public class TradeRefundRepository {
    private final JdbcTemplate jdbc;

    public TradeRefundRepository(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    /** 锁定订单以串行化同一订单的退款、支付后状态与后续售后聚合。 */
    public Order lockOrder(long orderId) {
        List<Order> rows = jdbc.query("""
                SELECT id,user_id,shop_id,product_title,status,after_sale_status
                  FROM voucher_order WHERE id=? FOR UPDATE
                """, (rs, row) -> new Order(rs.getLong("id"), rs.getLong("user_id"),
                rs.getLong("shop_id"), rs.getString("product_title"), rs.getString("status"),
                rs.getString("after_sale_status")), orderId);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    /** 单券退款入口先以不可变券归属解析订单ID，随后仍按订单优先顺序加锁。 */
    public Long findOwnedVoucherOrder(long voucherId, long userId) {
        List<Long> rows = jdbc.query("SELECT order_id FROM user_voucher WHERE id=? AND user_id=?",
                (rs, row) -> rs.getLong("order_id"), voucherId, userId);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    /** 调用方按ID升序逐行加锁，避免多券申请互相反序等待。 */
    public Voucher lockVoucher(long voucherId) {
        List<Voucher> rows = jdbc.query("""
                SELECT id,user_id,order_id,sequence_no,product_id,shop_id,total_use_count,
                       remaining_use_count,sale_amount,merchant_subsidy_amount,
                       platform_discount_amount,customer_paid_amount,refund_anytime,
                       refund_expired,status,expire_time
                  FROM user_voucher WHERE id=? FOR UPDATE
                """, (rs, row) -> voucher(rs), voucherId);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    public int markRefunding(long voucherId, LocalDateTime now) {
        return jdbc.update("""
                UPDATE user_voucher SET status='REFUNDING',update_time=?
                 WHERE id=? AND status='UNUSED'
                """, now, voucherId);
    }

    public int markOrderRefunding(long orderId, LocalDateTime now) {
        return jdbc.update("""
                UPDATE voucher_order SET after_sale_status='REFUNDING',update_time=?
                 WHERE id=? AND status='PAID'
                """, now, orderId);
    }

    /** 人工审核通过后确认订单进入退款中，重复的退款中状态保持幂等。 */
    public int confirmOrderRefunding(long orderId, LocalDateTime now) {
        return jdbc.update("""
                UPDATE voucher_order SET after_sale_status='REFUNDING',update_time=?
                 WHERE id=? AND status='PAID'
                   AND after_sale_status IN
                       ('APPLYING','UNDER_REVIEW','APPROVED','REFUNDING','REFUND_FAILED')
                """, now, orderId);
    }

    /** 驳回退款时只释放仍由该退款流程占用的券。 */
    public int restoreVoucher(long voucherId, boolean redeemed, LocalDateTime now) {
        return jdbc.update("""
                UPDATE user_voucher SET status=?,update_time=?
                 WHERE id=? AND status='REFUNDING'
                """, redeemed ? "USED" : "UNUSED", now, voucherId);
    }

    /** 渠道成功后只把仍由退款流程占用的券推进为已退款。 */
    public int markRefunded(long voucherId, LocalDateTime now) {
        return jdbc.update("""
                UPDATE user_voucher SET status='REFUNDED',refund_time=?,update_time=?
                 WHERE id=? AND status='REFUNDING'
                """, now, now, voucherId);
    }

    /** 根据trade自有全部券事实计算成功退款后的订单售后汇总。 */
    public OrderRefundSummary refreshOrderAfterSuccess(long orderId, LocalDateTime now) {
        Long total = jdbc.queryForObject(
                "SELECT COUNT(*) FROM user_voucher WHERE order_id=?", Long.class, orderId);
        Long refunded = jdbc.queryForObject("""
                SELECT COUNT(*) FROM user_voucher WHERE order_id=? AND status='REFUNDED'
                """, Long.class, orderId);
        long all = total == null ? 0 : total;
        long done = refunded == null ? 0 : refunded;
        if (all < 1 || done < 1 || done > all) {
            throw com.roamly.trade.exception.BusinessException.conflict(
                    "REFUND_ORDER_FACT_INVALID", "订单退款事实不完整");
        }
        boolean fullyRefunded = done == all;
        String status = fullyRefunded ? "REFUNDED" : "PARTIALLY_REFUNDED";
        int updated = jdbc.update("""
                UPDATE voucher_order
                   SET after_sale_status=?,refund_time=CASE WHEN ? THEN ? ELSE refund_time END,
                       update_time=?
                 WHERE id=? AND status='PAID'
                """, status, fullyRefunded, now, now, orderId);
        if (updated != 1) {
            throw com.roamly.trade.exception.BusinessException.conflict(
                    "REFUND_ORDER_NOT_ELIGIBLE", "订单当前不可退款");
        }
        return new OrderRefundSummary(status, fullyRefunded);
    }

    /** 渠道重试耗尽时只推进订单失败汇总，券继续保持退款中等待人工处理。 */
    public int markOrderRefundFailed(long orderId, LocalDateTime now) {
        return jdbc.update("""
                UPDATE voucher_order SET after_sale_status='REFUND_FAILED',update_time=?
                 WHERE id=? AND status='PAID'
                """, now, orderId);
    }

    /** trade以自有券事实重算订单售后汇总，不接受finance传入的派生状态。 */
    public String refreshOrderAfterRejection(long orderId, LocalDateTime now) {
        Long total = jdbc.queryForObject(
                "SELECT COUNT(*) FROM user_voucher WHERE order_id=?", Long.class, orderId);
        Long refunded = jdbc.queryForObject("""
                SELECT COUNT(*) FROM user_voucher WHERE order_id=? AND status='REFUNDED'
                """, Long.class, orderId);
        long all = total == null ? 0 : total;
        long done = refunded == null ? 0 : refunded;
        String status = done == 0 ? "REJECTED" : done >= all
                ? "REFUNDED" : "PARTIALLY_REFUNDED";
        int updated = jdbc.update("""
                UPDATE voucher_order SET after_sale_status=?,update_time=?
                 WHERE id=? AND status='PAID'
                """, status, now, orderId);
        if (updated != 1) {
            throw com.roamly.trade.exception.BusinessException.conflict(
                    "REFUND_ORDER_NOT_ELIGIBLE", "订单当前不可退款");
        }
        return status;
    }

    private Voucher voucher(ResultSet rs) throws SQLException {
        var expiry = rs.getTimestamp("expire_time");
        return new Voucher(rs.getLong("id"), rs.getLong("user_id"), rs.getLong("order_id"),
                rs.getInt("sequence_no"), rs.getLong("product_id"), rs.getLong("shop_id"),
                rs.getInt("total_use_count"), rs.getInt("remaining_use_count"),
                rs.getLong("sale_amount"), rs.getLong("merchant_subsidy_amount"),
                rs.getLong("platform_discount_amount"), rs.getLong("customer_paid_amount"),
                rs.getBoolean("refund_anytime"), rs.getBoolean("refund_expired"),
                rs.getString("status"), expiry == null ? null : expiry.toLocalDateTime());
    }

    public record Order(long id, long userId, long shopId, String productTitle,
            String status, String afterSaleStatus) {}

    public record Voucher(long id, long userId, long orderId, int sequenceNo,
            long productId, long shopId, int totalUseCount, int remainingUseCount,
            long saleAmount, long merchantSubsidyAmount, long platformDiscountAmount,
            long customerPaidAmount, boolean refundAnytime, boolean refundExpired,
            String status, LocalDateTime expireTime) {}

    /** trade权威券事实计算出的订单退款汇总。 */
    public record OrderRefundSummary(String status, boolean fullyRefunded) {}
}
