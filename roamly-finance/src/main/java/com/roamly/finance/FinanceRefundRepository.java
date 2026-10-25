package com.roamly.finance;

import com.roamly.api.trade.RefundReservationReceipt;
import com.roamly.api.trade.RefundVoucherSnapshot;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** 退款持久化仅访问finance自有退款、支付和任务表。 */
@Repository
public class FinanceRefundRepository {
    private final JdbcTemplate jdbc;

    /** 创建只访问finance数据库的退款仓储。 */
    public FinanceRefundRepository(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    /** 写入退款主事实。 */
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

    /** 写入一张券的退款金额快照。 */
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

    /** 创建等待Worker领取的渠道执行尝试。 */
    public int insertAttempt(long id, long refundId, String idempotencyKey,
            long amount, String scenario) {
        return jdbc.update("""
                INSERT INTO voucher_refund_attempt
                  (id,refund_id,idempotency_key,status,mock_scenario,request_amount,retry_count)
                VALUES (?,? ,?,'WAITING',?,?,0)
                """, id, refundId, idempotencyKey, scenario, amount);
    }

    /** 查询订单最近一条支付渠道事实。 */
    public String findPaymentProvider(long orderId) {
        List<String> rows = jdbc.query("""
                SELECT provider FROM payment_transaction WHERE order_id=?
                 ORDER BY id DESC LIMIT 1
                """, (rs, row) -> rs.getString("provider"), orderId);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    /** 按主键查询退款事实。 */
    public Refund findRefund(long id) {
        List<Refund> rows = jdbc.query("SELECT * FROM voucher_refund WHERE id=?",
                (rs, row) -> refund(rs), id);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    /** 锁定退款主事实，串行化审核、执行领取和结果回写。 */
    public Refund lockRefund(long id) {
        List<Refund> rows = jdbc.query("SELECT * FROM voucher_refund WHERE id=? FOR UPDATE",
                (rs, row) -> refund(rs), id);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    /** 在锁退款前固定取得订单级协调锁，避免同订单并发驳回遗漏最终汇总。 */
    public void lockRefundOrder(long orderId) {
        jdbc.update("""
                INSERT INTO refund_order_decision_guard(order_id) VALUES (?)
                ON DUPLICATE KEY UPDATE created_time=refund_order_decision_guard.created_time
                """, orderId);
        jdbc.queryForObject("""
                SELECT order_id FROM refund_order_decision_guard WHERE order_id=? FOR UPDATE
                """, Long.class, orderId);
    }

    /** 当前退款是否已拥有渠道尝试；用于保持单体的重复审核行为。 */
    public boolean hasAttempt(long refundId) {
        Long count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM voucher_refund_attempt WHERE refund_id=?", Long.class,
                refundId);
        return count != null && count > 0;
    }

    /**
     * 锁定并读取同订单仍处于审核或执行中的其他退款。
     *
     * <p>审核事务在取得订单协调锁前已读取退款快照。这里必须使用当前读，避免默认
     * REPEATABLE READ继续看到等待协调锁前的旧状态，导致并发驳回都跳过最终汇总。
     */
    public boolean hasOtherActiveRefund(long refundId, long orderId) {
        List<Long> rows = jdbc.query("""
                SELECT id FROM voucher_refund
                 WHERE order_id=? AND id<>? AND status IN ('REQUESTED','PROCESSING')
                 ORDER BY id FOR UPDATE
                """, (rs, row) -> rs.getLong("id"), orderId, refundId);
        return !rows.isEmpty();
    }

    public int approve(long refundId, long adminId, long amount,
            String reviewNote, int expectedVersion, LocalDateTime now) {
        return jdbc.update("""
                UPDATE voucher_refund
                   SET status='PROCESSING',decision_status='MANUAL_APPROVED',
                       execution_status='WAITING_EXECUTION',approved_amount=?,approved_time=?,
                       current_handler_id=?,reviewer_admin_id=?,review_note=?,version=version+1,
                       updated_time=?
                 WHERE id=? AND status='REQUESTED' AND version=?
                """, amount, now, adminId, adminId, reviewNote, now, refundId, expectedVersion);
    }

    public int reject(long refundId, long adminId, String reason,
            int expectedVersion, LocalDateTime now) {
        return jdbc.update("""
                UPDATE voucher_refund
                   SET status='REJECTED',decision_status='REJECTED',
                       execution_status='NOT_STARTED',reject_reason=?,processed_time=?,
                       current_handler_id=?,reviewer_admin_id=?,review_note=?,version=version+1,
                       updated_time=?
                 WHERE id=? AND status='REQUESTED' AND version=?
                """, reason, now, adminId, adminId, reason, now, refundId, expectedVersion);
    }

    public int failPendingItems(long refundId, LocalDateTime now) {
        return jdbc.update("""
                UPDATE voucher_refund_item SET status='FAILED',updated_time=?
                 WHERE refund_id=? AND status='PENDING'
                """, now, refundId);
    }

    /** 按消费者归属查询退款事实，缺失与越权使用同一空结果。 */
    public Refund findRefundForUser(long id, long userId) {
        List<Refund> rows = jdbc.query("SELECT * FROM voucher_refund WHERE id=? AND user_id=?",
                (rs, row) -> refund(rs), id, userId);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    /** 按消费者、可选状态和创建时间倒序分页。 */
    public RefundPage findRefunds(long userId, String status, int page, int size) {
        String predicate = status == null ? "user_id=?" : "user_id=? AND status=?";
        List<Object> parameters = new ArrayList<>();
        parameters.add(userId);
        if (status != null) parameters.add(status);
        return findRefundPage(predicate, parameters, page, size);
    }

    /** 按平台状态或工作队列查询全局退款工作台。 */
    public RefundPage findAdminRefunds(String status, String queue, int page, int size) {
        String predicate = "1=1";
        List<Object> parameters = new ArrayList<>();
        if (queue != null) {
            switch (queue) {
                case "PENDING_REVIEW" -> {
                    predicate = "decision_status=?"; parameters.add("PENDING_REVIEW");
                }
                case "WAITING_EXECUTION", "FAILED", "MANUAL_REQUIRED", "PARTIAL_SUCCESS",
                        "SUCCESS" -> {
                    predicate = "execution_status=?"; parameters.add(queue);
                }
                case "PROCESSING" -> {
                    predicate = "execution_status IN (?,?)";
                    parameters.add("PROCESSING"); parameters.add("RETRY_WAITING");
                }
                case "REJECTED" -> {
                    predicate = "decision_status=?"; parameters.add("REJECTED");
                }
                default -> throw new IllegalArgumentException("Unsupported refund queue");
            }
        } else if (status != null) {
            predicate = "status=?";
            parameters.add(status);
        }
        return findRefundPage(predicate, parameters, page, size);
    }

    private RefundPage findRefundPage(String predicate, List<Object> parameters,
            int page, int size) {
        Long total = jdbc.queryForObject("SELECT COUNT(*) FROM voucher_refund WHERE " + predicate,
                Long.class, parameters.toArray());
        parameters.add(size);
        parameters.add((long) (page - 1) * size);
        List<Refund> rows = jdbc.query("SELECT * FROM voucher_refund WHERE " + predicate
                        + " ORDER BY created_time DESC,id DESC LIMIT ? OFFSET ?",
                (rs, row) -> refund(rs), parameters.toArray());
        return new RefundPage(rows, total == null ? 0 : total);
    }

    /** 查询一笔退款的逐券明细。 */
    public List<Item> findItems(long refundId) {
        return jdbc.query("SELECT * FROM voucher_refund_item WHERE refund_id=? ORDER BY id",
                (rs, row) -> item(rs), refundId);
    }

    /** 批量查询一页退款的逐券明细，避免列表逐行访问数据库。 */
    public Map<Long, List<Item>> findItemsByRefundIds(List<Long> refundIds) {
        if (refundIds.isEmpty()) return Map.of();
        String placeholders = String.join(",", Collections.nCopies(refundIds.size(), "?"));
        List<ItemRow> rows = jdbc.query("SELECT * FROM voucher_refund_item WHERE refund_id IN ("
                        + placeholders + ") ORDER BY refund_id,id",
                (rs, row) -> new ItemRow(rs.getLong("refund_id"), item(rs)), refundIds.toArray());
        Map<Long, List<Item>> grouped = new LinkedHashMap<>();
        rows.forEach(row -> grouped.computeIfAbsent(row.refundId(), ignored -> new ArrayList<>())
                .add(row.item()));
        grouped.replaceAll((ignored, items) -> List.copyOf(items));
        return Map.copyOf(grouped);
    }

    /** 按创建顺序读取一笔退款的全部渠道尝试。 */
    public List<Attempt> findAttempts(long refundId) {
        return jdbc.query("""
                SELECT status,failure_message,retry_count,started_time,finished_time
                  FROM voucher_refund_attempt WHERE refund_id=? ORDER BY created_time,id
                """, (rs, row) -> new Attempt(rs.getString("status"),
                rs.getString("failure_message"), rs.getInt("retry_count"),
                time(rs, "started_time"), time(rs, "finished_time")), refundId);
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
                rs.getInt("version"), time(rs, "requested_time"), time(rs, "processed_time"),
                time(rs, "approved_time"));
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
            LocalDateTime requestedTime, LocalDateTime processedTime,
            LocalDateTime approvedTime) {}

    public record Item(long id, long voucherId, boolean redeemed, long saleAmount,
            long customerPaidAmount, long platformSubsidyAmount, long merchantSubsidyAmount,
            long serviceFeeAmount, long refundableAmount, long refundAmount, String status,
            long reversedIncomeAmount, long refundedServiceFeeAmount) {}

    public record RefundPage(List<Refund> items, long total) {
        public RefundPage { items = List.copyOf(items); }
    }

    public record Attempt(String status, String failureMessage, int retryCount,
            LocalDateTime startedTime, LocalDateTime finishedTime) {}

    private record ItemRow(long refundId, Item item) {}
}
