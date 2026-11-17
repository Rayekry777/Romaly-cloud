package com.roamly.finance.repository;

import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** 只读finance自有退款事实，为客服建单提供最小归属上下文。 */
@Repository
public class FinanceSupportContextRepository {
    private final JdbcTemplate jdbc;

    public FinanceSupportContextRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** 读取属于指定消费者的退款所绑定订单ID。 */
    public Long findRefundOrder(long userId, long refundId) {
        List<Long> rows = jdbc.query(
                "SELECT order_id FROM voucher_refund WHERE id=? AND user_id=?",
                (result, row) -> result.getLong(1), refundId, userId);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    /** 读取属于指定门店的退款所绑定订单ID。 */
    public Long findMerchantRefundOrder(long shopId, long refundId) {
        List<Long> rows = jdbc.query(
                "SELECT order_id FROM voucher_refund WHERE id=? AND shop_id=?",
                (result, row) -> result.getLong(1), refundId, shopId);
        return rows.isEmpty() ? null : rows.getFirst();
    }
}
