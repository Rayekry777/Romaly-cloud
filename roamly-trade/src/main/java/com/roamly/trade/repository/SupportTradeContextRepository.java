package com.roamly.trade.repository;

import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** 只读trade自有订单、用户券和核销事实，为客服建单提供最小归属上下文。 */
@Repository
public class SupportTradeContextRepository {
    private final JdbcTemplate jdbc;

    public SupportTradeContextRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** 读取属于指定消费者的订单ID。 */
    public Long findOrder(long userId, long orderId) {
        return one("SELECT id FROM voucher_order WHERE id=? AND user_id=?", orderId, userId);
    }

    /** 读取属于指定消费者的用户券所绑定订单ID。 */
    public Long findVoucherOrder(long userId, long voucherId) {
        return one("SELECT order_id FROM user_voucher WHERE id=? AND user_id=?", voucherId, userId);
    }

    /** 通过用户券归属读取核销记录所绑定订单ID。 */
    public Long findRedemptionOrder(long userId, long redemptionId) {
        return one("""
                SELECT r.order_id FROM voucher_redemption r
                JOIN user_voucher v ON v.id=r.voucher_id
                WHERE r.id=? AND v.user_id=?
                """, redemptionId, userId);
    }

    /** 读取属于指定门店的订单ID。 */
    public Long findMerchantOrder(long shopId, long orderId) {
        return one("SELECT id FROM voucher_order WHERE id=? AND shop_id=?", orderId, shopId);
    }

    /** 读取属于指定门店的用户券所绑定订单ID。 */
    public Long findMerchantVoucherOrder(long shopId, long voucherId) {
        return one("SELECT order_id FROM user_voucher WHERE id=? AND shop_id=?", voucherId, shopId);
    }

    /** 读取属于指定门店的核销记录所绑定订单ID。 */
    public Long findMerchantRedemptionOrder(long shopId, long redemptionId) {
        return one("SELECT order_id FROM voucher_redemption WHERE id=? AND shop_id=?",
                redemptionId, shopId);
    }

    private Long one(String sql, Object... arguments) {
        List<Long> rows = jdbc.query(sql, (result, row) -> result.getLong(1), arguments);
        return rows.isEmpty() ? null : rows.getFirst();
    }
}
