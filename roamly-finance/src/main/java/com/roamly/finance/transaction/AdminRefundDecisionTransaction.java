package com.roamly.finance.transaction;

import com.roamly.finance.event.FinanceRefundEventStore;
import com.roamly.finance.exception.FinanceBusinessException;
import com.roamly.finance.repository.FinanceRefundRepository;
import com.roamly.finance.security.FinanceAuthorityGateway;

import com.baomidou.mybatisplus.core.incrementer.IdentifierGenerator;
import com.roamly.api.trade.RefundDecisionCommand;
import com.roamly.api.trade.RefundDecisionReceipt;
import com.roamly.api.trade.RefundDecisionVoucher;
import com.roamly.infrastructure.event.JdbcCommandDeduplication;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import org.apache.seata.core.context.RootContext;
import org.apache.seata.spring.annotation.GlobalTransactional;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/** 将finance审核事实、trade券状态、执行尝试和Outbox作为一个短全局事务提交。 */
@Component
public class AdminRefundDecisionTransaction {
    private static final String COMMAND = "ADMIN_REFUND_DECISION";
    private final FinanceAuthorityGateway authorities;
    private final FinanceRefundRepository refunds;
    private final FinanceRefundEventStore events;
    private final JdbcCommandDeduplication commands;
    private final IdentifierGenerator identifiers;
    private final JsonMapper json;
    private final Clock clock;
    private final String mockScenario;

    @Autowired
    public AdminRefundDecisionTransaction(FinanceAuthorityGateway authorities,
            FinanceRefundRepository refunds, FinanceRefundEventStore events,
            JdbcTemplate jdbc, PlatformTransactionManager transactions,
            IdentifierGenerator identifiers, JsonMapper json, Clock clock,
            @Value("${ray.refund.mock.outcome:SUCCESS}") String mockScenario) {
        this(authorities, refunds, events, new JdbcCommandDeduplication(jdbc, transactions),
                identifiers, json, clock, mockScenario);
    }

    AdminRefundDecisionTransaction(FinanceAuthorityGateway authorities,
            FinanceRefundRepository refunds, FinanceRefundEventStore events,
            JdbcCommandDeduplication commands, IdentifierGenerator identifiers,
            JsonMapper json, Clock clock, String mockScenario) {
        this.authorities = authorities; this.refunds = refunds; this.events = events;
        this.commands = commands; this.identifiers = identifiers; this.json = json;
        this.clock = clock; this.mockScenario = mockScenario == null
                ? "SUCCESS" : mockScenario.trim().toUpperCase(java.util.Locale.ROOT);
    }

    /** 先取得订单守卫和原执行事实锁，再进入审核命令去重与trade状态修改。 */
    @Transactional
    @GlobalTransactional(name = "roamly-admin-refund-decision", timeoutMills = 10_000,
            rollbackFor = Exception.class)
    public Outcome decide(long refundId, long adminId, boolean approve, String reason,
            String idempotencyKey, String traceId) {
        requireGlobalTransaction();
        FinanceRefundRepository.Refund snapshot = refunds.findRefund(refundId);
        if (snapshot == null) {
            throw FinanceBusinessException.notFound("REFUND_NOT_FOUND", "退款记录不存在");
        }
        refunds.lockRefundOrder(snapshot.orderId());
        // 与Worker统一先锁attempt再锁refund；人工重试不能抢占有效租约。
        var attempts = refunds.lockExecutionAttempts(refundId);
        FinanceRefundRepository.Refund locked = refunds.lockRefund(refundId);
        if (locked == null) {
            throw FinanceBusinessException.notFound("REFUND_NOT_FOUND", "退款记录不存在");
        }
        if (!("REQUESTED".equals(locked.status()) || approve && "FAILED".equals(locked.status()))
                || "REQUESTED".equals(locked.status())
                    && (!attempts.isEmpty() || refunds.hasAttempt(refundId))) {
            return new Outcome(refundId, false, RootContext.getXID());
        }
        boolean retry = "FAILED".equals(locked.status());
        FinanceRefundRepository.ExecutionAttempt retryAttempt = retry
                ? retryAttempt(attempts) : null;
        String fingerprint = sha256(refundId + "|" + adminId + "|" + approve + "|"
                + (reason == null ? "" : reason));
        try {
            var result = commands.execute("admin", COMMAND, idempotencyKey, fingerprint, () -> {
                FinanceRefundRepository.Refund refund = locked;
                var items = refunds.findItems(refundId);
                if (items.isEmpty()) {
                    throw new FinanceBusinessException(500,
                            "REFUND_ITEM_FACT_MISSING", "退款明细不存在");
                }
                boolean otherActive = !approve
                        && refunds.hasOtherActiveRefund(refundId, refund.orderId());
                LocalDateTime now = LocalDateTime.now(clock).truncatedTo(ChronoUnit.SECONDS);
                var tradeCommand = new RefundDecisionCommand(Long.toString(refundId),
                        Long.toString(refund.orderId()), approve ? "APPROVED" : "REJECTED",
                        items.stream().map(item -> new RefundDecisionVoucher(
                                Long.toString(item.voucherId()), item.redeemed())).toList(),
                        !approve && !otherActive, now);
                RefundDecisionReceipt receipt = authorities.decideRefund(
                        derivedKey(idempotencyKey, ":trade"), tradeCommand);
                validateReceipt(refund, approve, receipt);
                int updated = approve
                        ? refunds.approve(refundId, adminId, refund.amount(), reason,
                                refund.version(), now)
                        : refunds.reject(refundId, adminId, reason, refund.version(), now);
                if (updated != 1) {
                    throw FinanceBusinessException.conflict(
                            "REFUND_STATE_CONFLICT", "退款状态已变化");
                }
                if (approve) {
                    if (retryAttempt != null) {
                        if (refunds.resetAttempt(retryAttempt.id(), mockScenario) != 1) {
                            throw FinanceBusinessException.conflict(
                                    "REFUND_EXECUTION_STATE_CONFLICT", "退款执行状态已变化");
                        }
                        refunds.resetFailedItems(refundId, now);
                    } else if (refunds.insertAttempt(identifiers.nextId(this).longValue(), refundId,
                            derivedKey(idempotencyKey, ":execute"), refund.amount(), mockScenario) != 1) {
                        throw new IllegalStateException("Refund attempt insert returned no row");
                    }
                } else {
                    refunds.failPendingItems(refundId, now);
                }
                String xid = RootContext.getXID();
                events.appendDecision(refund, adminId, approve, reason, traceId, xid, now);
                return json.createObjectNode().put("refundId", Long.toString(refundId))
                        .put("changed", true).put("xid", xid);
            });
            return new Outcome(Long.parseLong(result.path("refundId").asString()),
                    result.path("changed").asBoolean(), result.path("xid").asString());
        } catch (JdbcCommandDeduplication.FingerprintConflict exception) {
            throw FinanceBusinessException.conflict("REFUND_DECISION_IDEMPOTENCY_CONFLICT",
                    "幂等键已用于不同退款审核请求");
        }
    }

    /** 历史多attempt仅在全部为失败终态时复用最早渠道键。 */
    private FinanceRefundRepository.ExecutionAttempt retryAttempt(
            java.util.List<FinanceRefundRepository.ExecutionAttempt> attempts) {
        if (attempts.isEmpty()) return null;
        boolean multiple = attempts.size() > 1;
        for (var attempt : attempts) {
            String status = attempt.status();
            if ("MANUAL_REQUIRED".equals(status) || "FAILED".equals(status)) continue;
            if ("PROCESSING".equals(status) && !multiple && !attempt.leaseActive()) continue;
            throw FinanceBusinessException.conflict("REFUND_EXECUTION_STATE_CONFLICT",
                    "退款执行状态已变化");
        }
        return attempts.getFirst();
    }

    private void validateReceipt(FinanceRefundRepository.Refund refund, boolean approve,
            RefundDecisionReceipt receipt) {
        try {
            boolean valid = Long.parseLong(receipt.refundId()) == refund.id()
                    && Long.parseLong(receipt.orderId()) == refund.orderId()
                    && (approve ? "APPROVED" : "REJECTED").equals(receipt.decision())
                    && receipt.orderAfterSaleStatus() != null;
            if (!valid) throw new IllegalArgumentException();
        } catch (RuntimeException exception) {
            throw new FinanceBusinessException(503, "TRADE_AUTHORITY_INVALID_RESPONSE",
                    "交易服务退款审核回执无效");
        }
    }

    private void requireGlobalTransaction() {
        if (RootContext.getXID() == null) {
            throw new FinanceBusinessException(503, "REFUND_GLOBAL_TRANSACTION_REQUIRED",
                    "退款审核必须在全局事务中提交");
        }
    }

    private String sha256(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
    }

    /** 派生键仍满足128字符公开上限，避免合法长幂等键在内部命令或尝试表中溢出。 */
    private String derivedKey(String key, String suffix) {
        return key.length() + suffix.length() <= 128
                ? key + suffix : "sha256:" + sha256(key + suffix);
    }

    public record Outcome(long refundId, boolean changed, String xid) {}
}
