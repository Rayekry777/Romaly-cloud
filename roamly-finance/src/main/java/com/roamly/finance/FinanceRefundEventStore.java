package com.roamly.finance;

import com.roamly.api.event.DomainEvent;
import com.roamly.api.trade.RefundReservationReceipt;
import com.roamly.infrastructure.event.JdbcOutbox;
import java.time.Clock;
import java.time.Instant;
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

    public FinanceRefundEventStore(JdbcTemplate jdbc, PlatformTransactionManager transactions,
            JsonMapper json) {
        this.outbox = new JdbcOutbox(jdbc, transactions);
        this.json = json;
        this.clock = Clock.systemUTC();
    }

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
        outbox.append(new DomainEvent(UUID.randomUUID().toString(), "RefundExecutionRequested",
                "VoucherRefund", Long.toString(refundId), 1, now, traceId,
                "roamly-finance", payload.deepCopy()), "roamly.refund-execution", xid);
        var realtime = json.createObjectNode().put("event", "REFUND_UPDATED")
                .put("refundId", Long.toString(refundId)).put("userId", receipt.userId());
        outbox.append(new DomainEvent(UUID.randomUUID().toString(), "REFUND_UPDATED",
                "VoucherRefund", Long.toString(refundId), 1, now, traceId,
                "roamly-finance", realtime), "roamly.realtime-event", xid);
    }

    public void markGlobalCommitted(String xid) {
        if (xid != null && !xid.isBlank()) {
            outbox.resolveGlobalOutcome(xid, JdbcOutbox.GlobalOutcome.COMMITTED,
                    "seata-global-transaction-returned-success");
        }
    }
}
