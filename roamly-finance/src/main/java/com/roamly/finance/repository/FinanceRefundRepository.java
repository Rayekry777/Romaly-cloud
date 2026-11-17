package com.roamly.finance.repository;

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

    /** 按商户或管理员来源写入退款，待人工审核时不生成通过金额或时间。 */
    public int insertManagedRefund(long id, RefundReservationReceipt receipt, String source,
            long applicantId, String reason, String description, String paymentProvider,
            String idempotencyKey, LocalDateTime now) {
        boolean approved = "AUTO_APPROVED".equals(receipt.decisionStatus());
        return jdbc.update("""
                INSERT INTO voucher_refund
                  (id,voucher_id,order_id,user_id,shop_id,source,applicant_id,amount,status,
                   reason,description,product_title,decision_status,execution_status,retry_count,
                   approved_amount,payment_provider,version,idempotency_key,requested_time,
                   approved_time,created_time,updated_time)
                VALUES (?,?,?,?,?,?,?,?,'REQUESTED',?,?,?,?,
                        'WAITING_EXECUTION',0,?,?,0,?,?,?,?,?)
                """, id, identifier(receipt.items().getFirst().voucherId()),
                identifier(receipt.orderId()), identifier(receipt.userId()),
                identifier(receipt.shopId()), source, applicantId, receipt.amount(), reason,
                description, receipt.productTitle(), receipt.decisionStatus(),
                approved ? receipt.amount() : null, paymentProvider, idempotencyKey,
                now, approved ? now : null, now, now);
    }

    /** 以全局唯一公开幂等键读取原业务指纹，不依赖新的命令去重命名空间。 */
    public Replay findReplay(String key) {
        List<Replay> rows = jdbc.query("""
                SELECT id,order_id,user_id,source,applicant_id,reason,description
                  FROM voucher_refund WHERE idempotency_key=?
                """, (rs, row) -> new Replay(rs.getLong("id"), rs.getLong("order_id"),
                rs.getLong("user_id"), rs.getString("source"), rs.getLong("applicant_id"),
                rs.getString("reason"), rs.getString("description")), key);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    /** 只有可靠Outbox已记录全局提交证据时，本地命令响应才可绕过权威服务重放。 */
    public boolean hasCommittedGlobalOutcome(long refundId, String xid) {
        if (xid == null || xid.isBlank()) return false;
        Long count = jdbc.queryForObject("""
                SELECT COUNT(*) FROM event_outbox
                 WHERE global_xid=? AND global_outcome='COMMITTED'
                   AND aggregate_type='VoucherRefund' AND aggregate_id=?
                """, Long.class, xid, Long.toString(refundId));
        return count != null && count > 0;
    }

    /** 订单协调锁内使用当前读获取活动退款券，避免可重复读使用等待锁前的旧快照。 */
    public List<Long> lockActiveVoucherIds(long orderId) {
        // Seata AT仅锁单表，分两次当前读，避免JOIN FOR UPDATE的锁解析限制。
        List<Long> ids = jdbc.query("""
                SELECT id FROM voucher_refund WHERE order_id=?
                  AND status IN ('REQUESTED','PROCESSING','SUCCEEDED') ORDER BY id FOR UPDATE
                """, (rs, row) -> rs.getLong("id"), orderId);
        if (ids.isEmpty()) return List.of();
        String placeholders = String.join(",", Collections.nCopies(ids.size(), "?"));
        return jdbc.query("SELECT voucher_id FROM voucher_refund_item WHERE refund_id IN ("
                        + placeholders + ") ORDER BY voucher_id,id FOR UPDATE",
                (rs, row) -> rs.getLong("voucher_id"), ids.toArray());
    }

    /** 锁定原执行尝试；人工重试复用渠道键而不另建一笔退款任务。 */
    public List<ExecutionAttempt> lockExecutionAttempts(long refundId) {
        return jdbc.query("SELECT *,lease_until>CURRENT_TIMESTAMP(6) AS lease_active "
                        + "FROM voucher_refund_attempt WHERE refund_id=? "
                        + "ORDER BY created_time,id FOR UPDATE",
                (rs, row) -> executionAttempt(rs), refundId);
    }

    /** 仅失败终态或数据库确认租约过期的执行中尝试可重置，保留首次渠道键。 */
    public int resetAttempt(long id, String mockScenario) {
        return jdbc.update("""
                UPDATE voucher_refund_attempt SET status='WAITING',retry_count=0,mock_scenario=?,
                  lease_owner=NULL,lease_until=NULL,next_retry_at=NULL,finished_time=NULL
                 WHERE id=? AND (status IN ('MANUAL_REQUIRED','FAILED')
                    OR (status='PROCESSING' AND lease_until<=CURRENT_TIMESTAMP(6)))
                """, mockScenario, id);
    }

    /** 人工重试恢复失败逐券项，金额及核销快照保持原值。 */
    public int resetFailedItems(long refundId, LocalDateTime now) {
        return jdbc.update("UPDATE voucher_refund_item SET status='PENDING',updated_time=? WHERE refund_id=? AND status='FAILED'",
                now, refundId);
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

    /** 在命令去重写入、trade锁或退款行锁之前取得订单守卫，统一跨来源写入顺序。 */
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

    /** 以版本条件推进人工审批并记录处理人。 */
    public int approve(long refundId, long adminId, long amount,
            String reviewNote, int expectedVersion, LocalDateTime now) {
        return jdbc.update("""
                UPDATE voucher_refund
                   SET status='PROCESSING',decision_status='MANUAL_APPROVED',
                       execution_status='WAITING_EXECUTION',approved_amount=?,approved_time=?,
                       current_handler_id=?,reviewer_admin_id=?,review_note=?,version=version+1,
                       updated_time=?
                 WHERE id=? AND status IN ('REQUESTED','FAILED') AND version=?
                """, amount, now, adminId, adminId, reviewNote, now, refundId, expectedVersion);
    }

    /** 以版本条件推进人工驳回并记录原因。 */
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

    /** 驳回时终止尚未执行的逐券明细。 */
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

    /** 查询当前到期或租约已过期的执行尝试，供消息唤醒与定时扫描共用。 */
    public List<Long> findRunnableAttemptIds(long refundId, int limit, LocalDateTime now) {
        if (refundId > 0) {
            return jdbc.query("""
                    SELECT id FROM voucher_refund_attempt
                     WHERE refund_id=? AND (((status IN ('WAITING','RETRY_WAITING')
                       AND (next_retry_at IS NULL OR next_retry_at<=?)
                       AND (lease_until IS NULL OR lease_until<=CURRENT_TIMESTAMP(6)))
                       OR (status='PROCESSING' AND lease_until<=CURRENT_TIMESTAMP(6))))
                     ORDER BY id LIMIT ?
                    """, (rs, row) -> rs.getLong("id"), refundId, now, limit);
        }
        return jdbc.query("""
                SELECT id FROM voucher_refund_attempt
                 WHERE (((status IN ('WAITING','RETRY_WAITING')
                   AND (next_retry_at IS NULL OR next_retry_at<=?)
                   AND (lease_until IS NULL OR lease_until<=CURRENT_TIMESTAMP(6)))
                   OR (status='PROCESSING' AND lease_until<=CURRENT_TIMESTAMP(6))))
                 ORDER BY id LIMIT ?
                """, (rs, row) -> rs.getLong("id"), now, limit);
    }

    /** 以条件更新原子领取执行权并递增实际渠道尝试次数。 */
    public int claimAttempt(long attemptId, String workerId, int leaseSeconds,
            LocalDateTime now) {
        return jdbc.update("""
                UPDATE voucher_refund_attempt
                   SET status='PROCESSING',lease_owner=?,
                       lease_until=TIMESTAMPADD(SECOND,?,CURRENT_TIMESTAMP(6)),
                       started_time=COALESCE(started_time,?),retry_count=retry_count+1
                 WHERE id=? AND (((status IN ('WAITING','RETRY_WAITING')
                   AND (next_retry_at IS NULL OR next_retry_at<=?)
                   AND (lease_until IS NULL OR lease_until<=CURRENT_TIMESTAMP(6)))
                   OR (status='PROCESSING' AND lease_until<=CURRENT_TIMESTAMP(6))))
                """, workerId, leaseSeconds, now, attemptId, now);
    }

    /** 查询执行尝试的渠道调用快照。 */
    public ExecutionAttempt findExecutionAttempt(long attemptId) {
        List<ExecutionAttempt> rows = jdbc.query(
                "SELECT *,lease_until>CURRENT_TIMESTAMP(6) AS lease_active "
                        + "FROM voucher_refund_attempt WHERE id=?",
                (rs, row) -> executionAttempt(rs), attemptId);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    /** 锁定执行尝试，保证租约校验与结果回写原子完成。 */
    public ExecutionAttempt lockExecutionAttempt(long attemptId) {
        List<ExecutionAttempt> rows = jdbc.query(
                "SELECT *,lease_until>CURRENT_TIMESTAMP(6) AS lease_active "
                        + "FROM voucher_refund_attempt WHERE id=? FOR UPDATE",
                (rs, row) -> executionAttempt(rs), attemptId);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    /** 领取后推进退款主事实为执行中。 */
    public int markRefundProcessing(long refundId, LocalDateTime now) {
        return jdbc.update("""
                UPDATE voucher_refund
                   SET status='PROCESSING',execution_status='PROCESSING',
                       execution_started_time=COALESCE(execution_started_time,?),
                       version=version+1,updated_time=?
                 WHERE id=? AND decision_status IN ('AUTO_APPROVED','MANUAL_APPROVED')
                   AND execution_status IN ('WAITING_EXECUTION','RETRY_WAITING','PROCESSING')
                """, now, now, refundId);
    }

    /** 领取后将尚未完成的逐券项推进为执行中。 */
    public int markItemsProcessing(long refundId, LocalDateTime now) {
        return jdbc.update("""
                UPDATE voucher_refund_item SET status='PROCESSING',updated_time=?
                 WHERE refund_id=? AND status IN ('PENDING','PROCESSING')
                """, now, refundId);
    }

    /** 渠道成功后完成执行尝试并释放租约。 */
    public int completeAttempt(long attemptId, String providerRefundNo, LocalDateTime now) {
        return jdbc.update("""
                UPDATE voucher_refund_attempt
                   SET status='SUCCESS',provider_refund_no=?,failure_code=NULL,
                       failure_message=NULL,lease_owner=NULL,lease_until=NULL,next_retry_at=NULL,
                       finished_time=?
                 WHERE id=? AND status='PROCESSING'
                """, providerRefundNo, now, attemptId);
    }

    /** 未完成渠道结果进入等待重试并释放租约。 */
    public int postponeAttempt(long attemptId, String providerRefundNo, String failureCode,
            String failureMessage, LocalDateTime nextRetryAt) {
        return jdbc.update("""
                UPDATE voucher_refund_attempt
                   SET status='RETRY_WAITING',provider_refund_no=?,failure_code=?,failure_message=?,
                       lease_owner=NULL,lease_until=NULL,next_retry_at=?,finished_time=NULL
                 WHERE id=? AND status='PROCESSING'
                """, providerRefundNo, failureCode, failureMessage, nextRetryAt, attemptId);
    }

    /** 重试耗尽后把执行尝试交给人工处理并释放租约。 */
    public int requireManualAttempt(long attemptId, String providerRefundNo, String failureCode,
            String failureMessage, LocalDateTime now) {
        return jdbc.update("""
                UPDATE voucher_refund_attempt
                   SET status='MANUAL_REQUIRED',provider_refund_no=?,failure_code=?,
                       failure_message=?,lease_owner=NULL,lease_until=NULL,next_retry_at=NULL,
                       finished_time=?
                 WHERE id=? AND status='PROCESSING'
                """, providerRefundNo, failureCode, failureMessage, now, attemptId);
    }

    /** 渠道成功后完成退款主事实。 */
    public int completeRefund(long refundId, String providerRefundNo,
            String paymentProvider, LocalDateTime now) {
        return jdbc.update("""
                UPDATE voucher_refund
                   SET status='SUCCEEDED',execution_status='SUCCESS',provider_refund_no=?,
                       payment_provider=?,failure_code=NULL,failure_message=NULL,
                       processed_time=?,version=version+1,updated_time=?
                 WHERE id=? AND status='PROCESSING' AND execution_status='PROCESSING'
                """, providerRefundNo, paymentProvider, now, now, refundId);
    }

    /** 未完成结果保持处理中并记录下一次恢复所需故障信息。 */
    public int postponeRefund(long refundId, String failureCode, String failureMessage,
            int retryCount, boolean retryableFailure, LocalDateTime now) {
        return jdbc.update("""
                UPDATE voucher_refund
                   SET status='PROCESSING',execution_status='RETRY_WAITING',failure_code=?,
                       failure_message=?,last_failure_time=?,retry_count=?,version=version+1,
                       updated_time=?
                 WHERE id=? AND status='PROCESSING'
                """, failureCode, failureMessage, retryableFailure ? now : null,
                retryCount, now, refundId);
    }

    /** 重试耗尽后将退款主事实推进为人工处理。 */
    public int requireManualRefund(long refundId, String failureCode, String failureMessage,
            int retryCount, LocalDateTime now) {
        return jdbc.update("""
                UPDATE voucher_refund
                   SET status='FAILED',execution_status='MANUAL_REQUIRED',failure_code=?,
                       failure_message=?,last_failure_time=?,retry_count=?,version=version+1,
                       updated_time=?
                 WHERE id=? AND status='PROCESSING'
                """, failureCode, failureMessage, now, retryCount, now, refundId);
    }

    /** 成功结果写入逐券实际退款金额。 */
    public int completeItems(long refundId, LocalDateTime now) {
        return jdbc.update("""
                UPDATE voucher_refund_item SET status='SUCCESS',refund_amount=refundable_amount,
                       updated_time=?
                 WHERE refund_id=? AND status='PROCESSING'
                """, now, refundId);
    }

    /** 人工处理终态将执行中的逐券项标记失败。 */
    public int failProcessingItems(long refundId, LocalDateTime now) {
        return jdbc.update("""
                UPDATE voucher_refund_item SET status='FAILED',updated_time=?
                 WHERE refund_id=? AND status='PROCESSING'
                """, now, refundId);
    }

    /** 按订单查询最近的支付渠道。 */
    public Payment findPayment(long orderId) {
        List<Payment> rows = jdbc.query("""
                SELECT id,provider,status FROM payment_transaction
                 WHERE order_id=? ORDER BY id DESC LIMIT 1
                """, (rs, row) -> new Payment(rs.getLong("id"), rs.getString("provider"),
                rs.getString("status")), orderId);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    /** 按处理完成时间汇总门店闭开区间内成功退款，主单金额不得被逐券连接放大。 */
    public DailyRefundSummary summarizeSuccessful(long shopId, LocalDateTime from,
            LocalDateTime to) {
        return jdbc.queryForObject("""
                SELECT
                  (SELECT COALESCE(SUM(COALESCE(r.approved_amount,r.amount)),0)
                     FROM voucher_refund r
                    WHERE r.shop_id=?
                      AND (r.execution_status IN ('SUCCESS','SUCCEEDED')
                           OR r.status='SUCCEEDED')
                      AND r.processed_time>=? AND r.processed_time<?) refund_amount,
                  (SELECT COUNT(DISTINCT i.voucher_id)
                     FROM voucher_refund_item i
                     JOIN voucher_refund r ON r.id=i.refund_id
                    WHERE r.shop_id=?
                      AND (r.execution_status IN ('SUCCESS','SUCCEEDED')
                           OR r.status='SUCCEEDED')
                      AND r.processed_time>=? AND r.processed_time<?)
                    refunded_voucher_count
                """, (rs, row) -> new DailyRefundSummary(
                rs.getLong("refunded_voucher_count"), rs.getLong("refund_amount")),
                shopId, from, to, shopId, from, to);
    }

    /** 根据trade权威汇总推进finance支付退款聚合状态。 */
    public int updatePaymentRefundStatus(long orderId, boolean fullyRefunded,
            LocalDateTime now) {
        return jdbc.update("""
                UPDATE payment_transaction SET status=?,updated_time=?
                 WHERE order_id=? AND status IN ('SUCCEEDED','PARTIALLY_REFUNDED')
                """, fullyRefunded ? "REFUNDED" : "PARTIALLY_REFUNDED", now, orderId);
    }

    /** 追加退款不可变账本；唯一业务事件约束负责幂等。 */
    public int insertRefundLedger(long id, long shopId, long orderId, Long voucherId,
            String businessEventId, String entryType, String accountSide, long amount,
            LocalDateTime now) {
        return jdbc.update("""
                INSERT INTO fund_ledger_entry
                  (id,shop_id,order_id,voucher_id,business_event_id,entry_type,account_side,
                   amount,commission_rate_bps,service_fee_base_amount,occurred_time,create_time)
                VALUES (?,?,?,?,?,?,?,?,NULL,NULL,?,?)
                """, id, shopId, orderId, voucherId, businessEventId, entryType, accountSide,
                amount, now, now);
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

    private ExecutionAttempt executionAttempt(ResultSet rs) throws SQLException {
        return new ExecutionAttempt(rs.getLong("id"), rs.getLong("refund_id"),
                rs.getString("idempotency_key"), rs.getString("status"),
                rs.getString("mock_scenario"), rs.getLong("request_amount"),
                rs.getInt("retry_count"), rs.getString("lease_owner"),
                time(rs, "lease_until"), rs.getBoolean("lease_active"));
    }

    private long identifier(String value) { return Long.parseLong(value); }
    private Long nullableLong(ResultSet rs, String name) throws SQLException {
        return rs.getObject(name, Long.class);
    }
    private LocalDateTime time(ResultSet rs, String name) throws SQLException {
        var value = rs.getTimestamp(name); return value == null ? null : value.toLocalDateTime();
    }

    /** finance保存的退款聚合事实。 */
    public record Refund(long id, long voucherId, long orderId, long userId, long shopId,
            long amount, String status, String reason, String description, String productTitle,
            String paymentProvider, String source, String rejectReason, String failureCode,
            String failureMessage, String providerRefundNo, String decisionStatus,
            String executionStatus, Long ticketId, LocalDateTime executionStartedTime,
            LocalDateTime lastFailureTime, int retryCount, Long currentHandlerId,
            Long reviewerAdminId, String reviewNote, int version,
            LocalDateTime requestedTime, LocalDateTime processedTime,
            LocalDateTime approvedTime) {}

    /** 退款申请的逐券金额与核销快照。 */
    public record Item(long id, long voucherId, boolean redeemed, long saleAmount,
            long customerPaidAmount, long platformSubsidyAmount, long merchantSubsidyAmount,
            long serviceFeeAmount, long refundableAmount, long refundAmount, String status,
            long reversedIncomeAmount, long refundedServiceFeeAmount) {}

    /** 稳定分页的退款事实集合。 */
    public record RefundPage(List<Refund> items, long total) {
        public RefundPage { items = List.copyOf(items); }
    }

    /** 时间线展示所需的最小执行尝试。 */
    public record Attempt(String status, String failureMessage, int retryCount,
            LocalDateTime startedTime, LocalDateTime finishedTime) {}

    /** Worker调用渠道所需的持久化尝试快照。 */
    public record ExecutionAttempt(long id, long refundId, String idempotencyKey,
            String status, String mockScenario, long requestAmount, int retryCount,
            String leaseOwner, LocalDateTime leaseUntil, boolean leaseActive) {}

    /** 最近支付渠道与聚合状态。 */
    public record Payment(long id, String provider, String status) {}

    /** 门店自然日成功退款金额及去重券数。 */
    public record DailyRefundSummary(long refundedVoucherCount, long refundAmount) {}

    /** 公开幂等键对应的原申请身份和输入，不包含任何敏感凭据。 */
    public record Replay(long id, long orderId, long userId, String source,
            long applicantId, String reason, String description) {}

    private record ItemRow(long refundId, Item item) {}
}
