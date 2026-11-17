package com.roamly.finance.event;

import com.roamly.finance.repository.FinanceRefundRepository;

import com.roamly.api.event.DomainEvent;
import com.roamly.api.trade.RefundReservationReceipt;
import com.roamly.infrastructure.event.JdbcOutbox;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.PlatformTransactionManager;
import tools.jackson.databind.json.JsonMapper;

/** 将退款申请事实、执行唤醒和实时刷新写入finance本地Outbox。 */
@Repository
public class FinanceRefundEventStore {
    private final JdbcOutbox outbox;
    private final JsonMapper json;
    private final Clock clock;

    /** 创建与finance本地事务共享数据源的Outbox仓储。 */
    public FinanceRefundEventStore(JdbcTemplate jdbc, PlatformTransactionManager transactions,
            JsonMapper json) {
        this.outbox = new JdbcOutbox(jdbc, transactions);
        this.json = json;
        this.clock = Clock.systemUTC();
    }

    /** 追加退款申请、执行唤醒与实时刷新事件。 */
    public void appendRequested(long refundId, RefundReservationReceipt receipt,
            String traceId, String xid) {
        Instant now = Instant.now(clock);
        var payload = json.createObjectNode().put("refundId", Long.toString(refundId))
                .put("orderId", receipt.orderId()).put("userId", receipt.userId())
                .put("shopId", receipt.shopId()).put("amount", receipt.amount())
                .put("status", "REQUESTED").put("decisionStatus", receipt.decisionStatus())
                .put("executionStatus", "WAITING_EXECUTION");
        outbox.append(new DomainEvent(UUID.randomUUID().toString(), "RefundStatusChanged",
                "VoucherRefund", Long.toString(refundId), 1, now, traceId,
                "roamly-finance", payload), "roamly.domain-event", xid);
        if ("AUTO_APPROVED".equals(receipt.decisionStatus())) {
            outbox.append(new DomainEvent(UUID.randomUUID().toString(), "RefundExecutionRequested",
                    "VoucherRefund", Long.toString(refundId), 1, now, traceId,
                    "roamly-finance", payload.deepCopy()), "roamly.refund-execution", xid);
        }
        var realtime = json.createObjectNode().put("event", "REFUND_UPDATED")
                .put("refundId", Long.toString(refundId)).put("userId", receipt.userId());
        outbox.append(new DomainEvent(UUID.randomUUID().toString(), "REFUND_UPDATED",
                "VoucherRefund", Long.toString(refundId), 1, now, traceId,
                "roamly-finance", realtime), "roamly.realtime-event", xid);
    }

    /** 人工审核事实与执行唤醒共享原XID，只有全局提交后才可发布。 */
    /** 追加人工审核事实；只有审批通过才包含执行唤醒。 */
    public void appendDecision(FinanceRefundRepository.Refund refund, long adminId,
            boolean approve, String reason, String traceId, String xid, LocalDateTime decidedAt) {
        Instant now = decidedAt.toInstant(ZoneOffset.ofHours(8));
        int version = refund.version() + 1;
        String status = approve ? "PROCESSING" : "REJECTED";
        String decision = approve ? "MANUAL_APPROVED" : "REJECTED";
        String execution = approve ? "WAITING_EXECUTION" : "NOT_STARTED";
        var payload = json.createObjectNode().put("refundId", Long.toString(refund.id()))
                .put("orderId", Long.toString(refund.orderId()))
                .put("userId", Long.toString(refund.userId()))
                .put("shopId", Long.toString(refund.shopId())).put("amount", refund.amount())
                .put("status", status).put("decisionStatus", decision)
                .put("executionStatus", execution).put("reviewerAdminId", Long.toString(adminId));
        if (reason != null) payload.put("reviewNote", reason);
        outbox.append(new DomainEvent(UUID.randomUUID().toString(), "RefundStatusChanged",
                "VoucherRefund", Long.toString(refund.id()), version, now, traceId,
                "roamly-finance", payload), "roamly.domain-event", xid);
        if (approve) {
            outbox.append(new DomainEvent(UUID.randomUUID().toString(),
                    "RefundExecutionRequested", "VoucherRefund", Long.toString(refund.id()),
                    version, now, traceId, "roamly-finance", payload.deepCopy()),
                    "roamly.refund-execution", xid);
        }
        var realtime = json.createObjectNode().put("event", "REFUND_UPDATED")
                .put("refundId", Long.toString(refund.id()))
                .put("userId", Long.toString(refund.userId()));
        outbox.append(new DomainEvent(UUID.randomUUID().toString(), "REFUND_UPDATED",
                "VoucherRefund", Long.toString(refund.id()), version, now, traceId,
                "roamly-finance", realtime), "roamly.realtime-event", xid);
    }

    /** 写入渠道结果事实与实时刷新；重试等待不重复产生执行唤醒。 */
    public void appendExecutionResult(FinanceRefundRepository.Refund refund, String status,
            String executionStatus, String failureCode, String traceId, String xid,
            LocalDateTime occurredAt) {
        Instant now = occurredAt.toInstant(ZoneOffset.ofHours(8));
        int version = refund.version() + 1;
        var payload = json.createObjectNode().put("refundId", Long.toString(refund.id()))
                .put("orderId", Long.toString(refund.orderId()))
                .put("userId", Long.toString(refund.userId()))
                .put("shopId", Long.toString(refund.shopId())).put("amount", refund.amount())
                .put("status", status).put("decisionStatus", refund.decisionStatus())
                .put("executionStatus", executionStatus);
        if (failureCode != null) payload.put("failureCode", failureCode);
        outbox.append(new DomainEvent(UUID.randomUUID().toString(), "RefundStatusChanged",
                "VoucherRefund", Long.toString(refund.id()), version, now, traceId,
                "roamly-finance", payload), "roamly.domain-event", xid);
        var realtime = json.createObjectNode().put("event", "REFUND_UPDATED")
                .put("refundId", Long.toString(refund.id()))
                .put("userId", Long.toString(refund.userId()));
        outbox.append(new DomainEvent(UUID.randomUUID().toString(), "REFUND_UPDATED",
                "VoucherRefund", Long.toString(refund.id()), version, now, traceId,
                "roamly-finance", realtime), "roamly.realtime-event", xid);
    }

    /** 在全局事务明确成功返回后开放同XID事件发布。 */
    public void markGlobalCommitted(String xid) {
        if (xid != null && !xid.isBlank()) {
            outbox.resolveGlobalOutcome(xid, JdbcOutbox.GlobalOutcome.COMMITTED,
                    "seata-global-transaction-returned-success");
        }
    }
}
