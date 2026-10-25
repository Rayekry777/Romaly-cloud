package com.roamly.finance;

import java.time.LocalDateTime;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** 只访问finance自有服务费规则和不可变核销账本。 */
@Repository
public class FinanceRedemptionRepository {
    private final JdbcTemplate jdbc;

    public FinanceRedemptionRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** 查询核销时刻优先级最高的门店规则，未命中时由调用方查询平台规则。 */
    public Integer findShopRate(long shopId, LocalDateTime occurredAt) {
        return rate("""
                SELECT rate_bps FROM commission_rule
                WHERE shop_id=? AND effective_from<=?
                  AND (effective_to IS NULL OR effective_to>?)
                ORDER BY effective_from DESC,id DESC LIMIT 1
                """, shopId, occurredAt, occurredAt);
    }

    /** 查询核销时刻的平台默认服务费规则。 */
    public Integer findDefaultRate(LocalDateTime occurredAt) {
        return rate("""
                SELECT rate_bps FROM commission_rule
                WHERE shop_id IS NULL AND effective_from<=?
                  AND (effective_to IS NULL OR effective_to>?)
                ORDER BY effective_from DESC,id DESC LIMIT 1
                """, occurredAt, occurredAt);
    }

    /** 追加商家本次核销毛收入贷方分录。 */
    public int insertRecognized(long id, long shopId, long orderId, long voucherId,
            long redemptionId, long amount, int rate, long feeBase, LocalDateTime occurredAt) {
        return insert(id, shopId, orderId, voucherId, "REDEMPTION-" + redemptionId,
                "REDEMPTION_RECOGNIZED", "CREDIT", amount, rate, feeBase, occurredAt);
    }

    /** 追加本次核销服务费借方分录。 */
    public int insertServiceFee(long id, long shopId, long orderId, long voucherId,
            long redemptionId, long amount, int rate, long feeBase, LocalDateTime occurredAt) {
        return insert(id, shopId, orderId, voucherId, "REDEMPTION-" + redemptionId,
                "SERVICE_FEE_RECOGNIZED", "DEBIT", amount, rate, feeBase, occurredAt);
    }

    private int insert(long id, long shopId, long orderId, long voucherId, String event,
            String type, String side, long amount, int rate, long feeBase, LocalDateTime occurredAt) {
        return jdbc.update("""
                INSERT INTO fund_ledger_entry
                  (id,shop_id,order_id,voucher_id,business_event_id,entry_type,account_side,amount,
                   commission_rate_bps,service_fee_base_amount,occurred_time,create_time)
                VALUES (?,?,?,?,?,?,?,?,?,?,?,?)
                """, id, shopId, orderId, voucherId, event, type, side, amount,
                rate, feeBase, occurredAt, occurredAt);
    }

    private Integer rate(String sql, Object... arguments) {
        List<Integer> values = jdbc.query(sql,
                (result, row) -> result.getInt("rate_bps"), arguments);
        return values.isEmpty() ? null : values.getFirst();
    }
}
