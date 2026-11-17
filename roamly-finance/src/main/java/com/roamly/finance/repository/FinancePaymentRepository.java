package com.roamly.finance.repository;

import java.time.LocalDateTime;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** 只读写finance自有支付交易与不可变账本事实。 */
@Repository
public class FinancePaymentRepository {
    private final JdbcTemplate jdbc;

    /** 使用finance专属数据源访问支付和账本事实。 */
    public FinancePaymentRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** 按订单和业务幂等键查询既有支付尝试。 */
    public PaymentFact findByOrderAndKey(long orderId, String idempotencyKey) {
        return one("""
                SELECT p.id,p.order_id,p.user_id,p.idempotency_key,p.provider,p.status,p.amount,
                       p.failure_reason,p.created_time,l.shop_id
                FROM payment_transaction p
                LEFT JOIN fund_ledger_entry l ON l.business_event_id=CONCAT('ORDER-',p.order_id)
                  AND l.entry_type='PAYMENT_FROZEN' AND l.account_side='CREDIT'
                WHERE p.order_id=? AND p.idempotency_key=? LIMIT 1
                """, orderId, idempotencyKey);
    }

    /** 锁定订单已有的完成支付生命周期，防止不同幂等键重复成功。 */
    public PaymentFact findCompletedForUpdate(long orderId) {
        PaymentFact payment = one("""
                SELECT id,order_id,user_id,idempotency_key,provider,status,amount,
                       failure_reason,created_time,NULL AS shop_id
                FROM payment_transaction
                WHERE order_id=? AND status IN ('SUCCEEDED','PARTIALLY_REFUNDED','REFUNDED')
                LIMIT 1 FOR UPDATE
                """, orderId);
        if (payment == null) return null;
        return new PaymentFact(payment.id(), payment.orderId(), payment.userId(),
                payment.idempotencyKey(), payment.provider(), payment.status(), payment.amount(),
                payment.failureReason(), payment.occurredAt(), findFrozenLedgerShopId(orderId));
    }

    /** 查询当前幂等键事实；未命中时回退到订单已有的完成支付生命周期。 */
    public PaymentFact findResolution(long orderId, String idempotencyKey) {
        PaymentFact keyed = findByOrderAndKey(orderId, idempotencyKey);
        if (keyed != null) return keyed;
        return one("""
                SELECT p.id,p.order_id,p.user_id,p.idempotency_key,p.provider,p.status,p.amount,
                       p.failure_reason,p.created_time,l.shop_id
                FROM payment_transaction p
                LEFT JOIN fund_ledger_entry l ON l.business_event_id=CONCAT('ORDER-',p.order_id)
                  AND l.entry_type='PAYMENT_FROZEN' AND l.account_side='CREDIT'
                WHERE p.order_id=? AND p.status IN ('SUCCEEDED','PARTIALLY_REFUNDED','REFUNDED')
                LIMIT 1
                """, orderId);
    }

    /** 追加一条支付尝试事实。 */
    public int insertPayment(long id, long orderId, long userId, String idempotencyKey,
            String provider, String status, long amount, String failureReason, LocalDateTime occurredAt) {
        return jdbc.update("""
                INSERT INTO payment_transaction
                  (id,order_id,user_id,idempotency_key,provider,status,amount,failure_reason,created_time,updated_time)
                VALUES (?,?,?,?,?,?,?,?,?,?)
                """, id, orderId, userId, idempotencyKey, provider, status, amount,
                failureReason, occurredAt, occurredAt);
    }

    /** 为成功支付追加不可变冻结账本。 */
    public int insertFrozenLedger(long id, long shopId, long orderId, long amount,
            LocalDateTime occurredAt) {
        return jdbc.update("""
                INSERT INTO fund_ledger_entry
                  (id,shop_id,order_id,voucher_id,business_event_id,entry_type,account_side,amount,
                   commission_rate_bps,service_fee_base_amount,occurred_time,create_time)
                VALUES (?,?,?,NULL,?,'PAYMENT_FROZEN','CREDIT',?,NULL,NULL,?,?)
                """, id, shopId, orderId, "ORDER-" + orderId, amount, occurredAt, occurredAt);
    }

    private PaymentFact one(String sql, Object... arguments) {
        List<PaymentFact> rows = jdbc.query(sql, (result, row) -> new PaymentFact(
                result.getLong("id"), result.getLong("order_id"), result.getLong("user_id"),
                result.getString("idempotency_key"), result.getString("provider"),
                result.getString("status"), result.getLong("amount"),
                result.getString("failure_reason"), result.getTimestamp("created_time").toLocalDateTime(),
                result.getObject("shop_id", Long.class)),
                arguments);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    /**
     * 在支付行完成锁定后单独读取冻结账本归属。
     * Seata 2.5.0 的MySQL锁定查询解析器不支持JOIN，因此不能把该查询合并回FOR UPDATE语句。
     */
    private Long findFrozenLedgerShopId(long orderId) {
        List<Long> shops = jdbc.query("""
                SELECT shop_id
                FROM fund_ledger_entry
                WHERE business_event_id=? AND entry_type='PAYMENT_FROZEN' AND account_side='CREDIT'
                LIMIT 1
                """, (result, row) -> result.getLong("shop_id"), "ORDER-" + orderId);
        return shops.isEmpty() ? null : shops.getFirst();
    }

    /** finance保存的单笔支付事实。 */
    public record PaymentFact(long id, long orderId, long userId, String idempotencyKey,
            String provider, String status, long amount, String failureReason,
            LocalDateTime occurredAt, Long shopId) {}
}
