package com.roamly.finance.repository;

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

    /** 锁定原核销毛收入分录，撤销金额必须使用历史快照而非当前商品或费率。 */
    public LedgerEntry lockRecognized(long redemptionId) {
        return ledger("REDEMPTION-" + redemptionId, "REDEMPTION_RECOGNIZED", "CREDIT");
    }

    /** 锁定原服务费；兼容早期佣金命名。 */
    public LedgerEntry lockServiceFee(long redemptionId) {
        LedgerEntry entry = ledger("REDEMPTION-" + redemptionId,
                "SERVICE_FEE_RECOGNIZED", "DEBIT");
        return entry == null ? ledger("REDEMPTION-" + redemptionId,
                "COMMISSION_RECOGNIZED", "DEBIT") : entry;
    }

    /** 任一原核销分录进入结算后，普通撤销必须失败关闭。 */
    public boolean isSettled(long redemptionId) {
        return Boolean.TRUE.equals(jdbc.query("""
                SELECT EXISTS(
                  SELECT 1 FROM settlement_item si
                  JOIN fund_ledger_entry le ON le.id=si.ledger_entry_id
                  WHERE le.business_event_id=?
                ) AS settled
                """, rs -> rs.next() && rs.getBoolean("settled"), "REDEMPTION-" + redemptionId));
    }

    /** 退款申请、执行中或已成功时禁止并行撤销，避免收入被冲回两次。 */
    public boolean hasBlockingRefund(long voucherId) {
        return Boolean.TRUE.equals(jdbc.query("""
                SELECT EXISTS(
                  SELECT 1 FROM voucher_refund_item i
                  JOIN voucher_refund r ON r.id=i.refund_id
                  WHERE i.voucher_id=? AND (
                    r.status IN ('REQUESTED','PROCESSING','SUCCEEDED') OR
                    r.execution_status IN ('NOT_STARTED','WAITING_EXECUTION','PROCESSING',
                      'SUCCESS','SUCCEEDED','PARTIAL_SUCCESS','RETRY_WAITING','MANUAL_REQUIRED')
                  )
                ) AS blocked
                """, rs -> rs.next() && rs.getBoolean("blocked"), voucherId));
    }

    public int insertReversedIncome(long id, LedgerEntry original,
            long redemptionId, LocalDateTime occurredAt) {
        return insert(id, original.shopId(), original.orderId(), original.voucherId(),
                "REDEMPTION-REVERSAL-" + redemptionId, "REDEMPTION_REVERSED", "DEBIT",
                -Math.abs(original.amount()), original.rate(), original.feeBase(), occurredAt);
    }

    public int insertReversedServiceFee(long id, LedgerEntry original,
            long redemptionId, LocalDateTime occurredAt) {
        return insert(id, original.shopId(), original.orderId(), original.voucherId(),
                "REDEMPTION-REVERSAL-" + redemptionId, "SERVICE_FEE_REVERSED", "CREDIT",
                Math.abs(original.amount()), original.rate(), original.feeBase(), occurredAt);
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

    private LedgerEntry ledger(String event, String type, String side) {
        List<LedgerEntry> values = jdbc.query("""
                SELECT shop_id,order_id,voucher_id,amount,commission_rate_bps,
                       service_fee_base_amount
                  FROM fund_ledger_entry
                 WHERE business_event_id=? AND entry_type=? AND account_side=?
                 FOR UPDATE
                """, (result, row) -> new LedgerEntry(result.getLong("shop_id"),
                result.getLong("order_id"), result.getLong("voucher_id"),
                result.getLong("amount"), result.getInt("commission_rate_bps"),
                result.getLong("service_fee_base_amount")), event, type, side);
        return values.isEmpty() ? null : values.getFirst();
    }

    public record LedgerEntry(long shopId, long orderId, long voucherId,
            long amount, int rate, long feeBase) {}
}
