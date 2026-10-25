package com.roamly.finance;

import com.roamly.api.trade.RefundReservationReceipt;
import com.roamly.api.trade.RefundVoucherSnapshot;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** 退款持久化仅访问finance自有退款、支付和任务表。 */
@Repository
public class FinanceRefundRepository {
    private final JdbcTemplate jdbc;
    public FinanceRefundRepository(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    public int insertRefund(long id, RefundReservationReceipt receipt, String reason,
            String description, String paymentProvider, String idempotencyKey,
            LocalDateTime now) {
        return jdbc.update("""
                INSERT INTO voucher_refund
                  (id,voucher_id,order_id,user_id,shop_id,source,applicant_id,amount,status,
                   reason,description,product_title,decision_status,execution_status,retry_count,
                   approved_amount,payment_provider,version,idempotency_key,requested_time,
                   approved_time,created_time,updated_time)
                VALUES (?,?,?,?,?,'CONSUMER',?,?,'REQUESTED',?,?,?,?,
                        'WAITING_EXECUTION',0,?,?,0,?,?,?,?,?)
                """, id, identifier(receipt.items().getFirst().voucherId()),
                identifier(receipt.orderId()), identifier(receipt.userId()),
                identifier(receipt.shopId()), identifier(receipt.userId()), receipt.amount(),
                reason, description, receipt.productTitle(), receipt.decisionStatus(),
                receipt.amount(), paymentProvider, idempotencyKey, now, now, now, now);
    }

    public int insertItem(long id, long refundId, RefundVoucherSnapshot item) {
        return jdbc.update("""
                INSERT INTO voucher_refund_item
                  (id,refund_id,voucher_id,redeemed,sale_amount,customer_paid_amount,
                   platform_subsidy_amount,merchant_subsidy_amount,service_fee_amount,
                   refundable_amount,refund_amount,status,reversed_income_amount,
                   refunded_service_fee_amount)
                VALUES (?,?,?,?,?,?,?,?,?,?,0,'PENDING',?,?)
                """, id, refundId, identifier(item.voucherId()), item.redeemed(),
                item.saleAmount(), item.customerPaidAmount(), item.platformSubsidyAmount(),
                item.merchantSubsidyAmount(), item.serviceFeeAmount(), item.refundableAmount(),
                item.reversedIncomeAmount(), item.refundedServiceFeeAmount());
    }

    public int insertAttempt(long id, long refundId, String idempotencyKey,
            long amount, String scenario) {
        return jdbc.update("""
                INSERT INTO voucher_refund_attempt
                  (id,refund_id,idempotency_key,status,mock_scenario,request_amount,retry_count)
                VALUES (?,? ,?,'WAITING',?,?,0)
                """, id, refundId, idempotencyKey, scenario, amount);
    }

    public String findPaymentProvider(long orderId) {
        List<String> rows = jdbc.query("""
                SELECT provider FROM payment_transaction WHERE order_id=?
                 ORDER BY id DESC LIMIT 1
                """, (rs, row) -> rs.getString("provider"), orderId);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    public Refund findRefund(long id) {
        List<Refund> rows = jdbc.query("SELECT * FROM voucher_refund WHERE id=?",
                (rs, row) -> refund(rs), id);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    public List<Item> findItems(long refundId) {
        return jdbc.query("SELECT * FROM voucher_refund_item WHERE refund_id=? ORDER BY id",
                (rs, row) -> item(rs), refundId);
    }

    private Refund refund(ResultSet rs) throws SQLException {
        return new Refund(rs.getLong("id"), rs.getLong("voucher_id"), rs.getLong("order_id"),
                rs.getLong("user_id"), rs.getLong("shop_id"), rs.getLong("amount"),
                rs.getString("status"), rs.getString("reason"), rs.getString("description"),
                rs.getString("product_title"), rs.getString("payment_provider"),
                rs.getString("source"), rs.getString("reject_reason"),
                rs.getString("failure_code"), rs.getString("failure_message"),
                rs.getString("provider_refund_no"), rs.getString("decision_status"),
                rs.getString("execution_status"), nullableLong(rs, "ticket_id"),
                time(rs, "execution_started_time"), time(rs, "last_failure_time"),
                rs.getInt("retry_count"), nullableLong(rs, "current_handler_id"),
                nullableLong(rs, "reviewer_admin_id"), rs.getString("review_note"),
                rs.getInt("version"), time(rs, "requested_time"), time(rs, "processed_time"));
    }

    private Item item(ResultSet rs) throws SQLException {
        return new Item(rs.getLong("id"), rs.getLong("voucher_id"),
                rs.getBoolean("redeemed"), rs.getLong("sale_amount"),
                rs.getLong("customer_paid_amount"), rs.getLong("platform_subsidy_amount"),
                rs.getLong("merchant_subsidy_amount"), rs.getLong("service_fee_amount"),
                rs.getLong("refundable_amount"), rs.getLong("refund_amount"),
                rs.getString("status"), rs.getLong("reversed_income_amount"),
                rs.getLong("refunded_service_fee_amount"));
    }

    private long identifier(String value) { return Long.parseLong(value); }
    private Long nullableLong(ResultSet rs, String name) throws SQLException {
        return rs.getObject(name, Long.class);
    }
    private LocalDateTime time(ResultSet rs, String name) throws SQLException {
        var value = rs.getTimestamp(name); return value == null ? null : value.toLocalDateTime();
    }

    public record Refund(long id, long voucherId, long orderId, long userId, long shopId,
            long amount, String status, String reason, String description, String productTitle,
            String paymentProvider, String source, String rejectReason, String failureCode,
            String failureMessage, String providerRefundNo, String decisionStatus,
            String executionStatus, Long ticketId, LocalDateTime executionStartedTime,
            LocalDateTime lastFailureTime, int retryCount, Long currentHandlerId,
            Long reviewerAdminId, String reviewNote, int version,
            LocalDateTime requestedTime, LocalDateTime processedTime) {}

    public record Item(long id, long voucherId, boolean redeemed, long saleAmount,
            long customerPaidAmount, long platformSubsidyAmount, long merchantSubsidyAmount,
            long serviceFeeAmount, long refundableAmount, long refundAmount, String status,
            long reversedIncomeAmount, long refundedServiceFeeAmount) {}
}
