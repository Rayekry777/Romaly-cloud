package com.roamly.trade.event;

import com.roamly.trade.service.ProductGlobalCommitDeliveryService;
import com.roamly.trade.dto.VoucherOrderSnapshot;

import com.roamly.api.event.DomainEvent;
import com.roamly.infrastructure.event.JdbcOutbox;
import java.time.Clock;
import java.time.Instant;
import java.util.UUID;
import com.roamly.api.finance.PaymentCaptureReceipt;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.PlatformTransactionManager;
import tools.jackson.databind.json.JsonMapper;

/** 将订单创建事实与订单行保存在同一trade事务，并等待Seata明确提交后发布。 */
@Repository
public class TradeOrderEventStore {
    static final String CREATED_EVENT_TYPE = "OrderCreated";
    static final String CLOSE_SCHEDULED_EVENT_TYPE = "OrderCloseScheduled";
    static final String CLOSED_EVENT_TYPE = "OrderClosed";
    static final String PAYMENT_SUCCEEDED_EVENT_TYPE = "PaymentSucceeded";
    static final String VOUCHER_ISSUED_EVENT_TYPE = "VoucherIssued";
    static final String REALTIME_EVENT_TYPE = "PAYMENT_UPDATED";
    static final String DOMAIN_TOPIC = "roamly.domain-event";
    static final String ORDER_DELAY_TOPIC = "roamly.order-delay";
    static final String REALTIME_TOPIC = "roamly.realtime-event";
    private final JdbcOutbox outbox;
    private final JsonMapper json;
    private final Clock clock;
    private final ProductGlobalCommitDeliveryService productCommitDelivery;

    @Autowired
    public TradeOrderEventStore(JdbcTemplate jdbc, PlatformTransactionManager transactions,
            JsonMapper json, Clock clock, ProductGlobalCommitDeliveryService productCommitDelivery) {
        this(new JdbcOutbox(jdbc, transactions), json, clock, productCommitDelivery);
    }

    TradeOrderEventStore(JdbcOutbox outbox, JsonMapper json, Clock clock) {
        this(outbox, json, clock, null);
    }

    TradeOrderEventStore(JdbcOutbox outbox, JsonMapper json, Clock clock,
            ProductGlobalCommitDeliveryService productCommitDelivery) {
        this.outbox = outbox;
        this.json = json;
        this.clock = clock;
        this.productCommitDelivery = productCommitDelivery;
    }

    public void appendCreated(VoucherOrderSnapshot order, String traceId, String xid) {
        String eventId = UUID.randomUUID().toString();
        var payload = json.createObjectNode()
                .put("orderId", order.id().toString())
                .put("userId", order.userId().toString())
                .put("productId", order.productId().toString())
                .put("shopId", order.shopId().toString())
                .put("quantity", order.quantity())
                .put("payAmount", order.payAmount())
                .put("status", order.status())
                .put("paymentExpireTime", order.paymentExpireTime().toString());
        outbox.append(new DomainEvent(eventId, CREATED_EVENT_TYPE, "VoucherOrder", order.id().toString(),
                0, Instant.now(clock), traceId, "roamly-trade", payload), DOMAIN_TOPIC, xid);
        if (productCommitDelivery != null) {
            productCommitDelivery.registerInGlobalBranch(xid, eventId);
        }
        var schedule = json.createObjectNode()
                .put("orderId", order.id().toString())
                .put("deliverAt", order.paymentExpireTime().toString());
        outbox.append(new DomainEvent(UUID.randomUUID().toString(), CLOSE_SCHEDULED_EVENT_TYPE,
                "VoucherOrder", order.id().toString(), 0, Instant.now(clock), traceId,
                "roamly-trade", schedule), ORDER_DELAY_TOPIC, xid);
    }

    /** 将不可变关单事实与订单状态保存在同一trade事务。 */
    public void appendClosed(VoucherOrderSnapshot order, String traceId, String xid) {
        appendClosed(order, traceId, xid, "PAYMENT_EXPIRED");
    }

    /** 主动取消复用关单事实，区分原因并容忍单体允许的空关联历史订单。 */
    public void appendCanceled(VoucherOrderSnapshot order, String traceId, String xid) {
        appendClosed(order, traceId, xid, "USER_CANCELED");
    }

    private void appendClosed(VoucherOrderSnapshot order, String traceId, String xid, String reason) {
        String eventId = UUID.randomUUID().toString();
        var payload = json.createObjectNode()
                .put("orderId", order.id().toString())
                .put("userId", order.userId().toString())
                .put("productId", order.productId() == null ? null : order.productId().toString())
                .put("shopId", order.shopId() == null ? null : order.shopId().toString())
                .put("quantity", order.quantity() == null ? 1 : order.quantity())
                .put("status", "CANCELED")
                .put("reason", reason);
        outbox.append(new DomainEvent(eventId, CLOSED_EVENT_TYPE, "VoucherOrder", order.id().toString(),
                1, Instant.now(clock), traceId, "roamly-trade", payload), DOMAIN_TOPIC, xid);
        if (productCommitDelivery != null) {
            productCommitDelivery.registerInGlobalBranch(xid, eventId);
        }
    }

    /** 将支付成功、发券和实时刷新意图与订单状态保存在同一trade分支。 */
    public void appendPaid(VoucherOrderSnapshot order, PaymentCaptureReceipt payment,
            String traceId, String xid) {
        var paymentPayload = json.createObjectNode()
                .put("orderId", order.id().toString())
                .put("userId", order.userId().toString())
                .put("shopId", order.shopId().toString())
                .put("transactionId", payment.transactionId())
                .put("amount", payment.amount())
                .put("status", payment.status())
                .put("paidTime", order.payTime().toString());
        String paymentEventId = UUID.randomUUID().toString();
        outbox.append(new DomainEvent(paymentEventId, PAYMENT_SUCCEEDED_EVENT_TYPE,
                "VoucherOrder", order.id().toString(), 1, Instant.now(clock), traceId,
                "roamly-trade", paymentPayload), DOMAIN_TOPIC, xid);
        if (productCommitDelivery != null) {
            productCommitDelivery.registerInGlobalBranch(xid, paymentEventId);
        }
        var voucherPayload = json.createObjectNode()
                .put("orderId", order.id().toString())
                .put("userId", order.userId().toString())
                .put("productId", order.productId().toString())
                .put("shopId", order.shopId().toString())
                .put("quantity", order.quantity());
        outbox.append(new DomainEvent(UUID.randomUUID().toString(), VOUCHER_ISSUED_EVENT_TYPE,
                "VoucherOrder", order.id().toString(), 1, Instant.now(clock), traceId,
                "roamly-trade", voucherPayload), DOMAIN_TOPIC, xid);
        var realtimePayload = json.createObjectNode()
                .put("event", REALTIME_EVENT_TYPE)
                .put("orderId", order.id().toString())
                .put("shopId", order.shopId().toString());
        outbox.append(new DomainEvent(UUID.randomUUID().toString(), REALTIME_EVENT_TYPE,
                "VoucherOrder", order.id().toString(), 1, Instant.now(clock), traceId,
                "roamly-trade", realtimePayload), REALTIME_TOPIC, xid);
    }

    /** 全局事务切面正常返回是本次请求可用的明确提交证据。 */
    public void markGlobalCommitted(String xid) {
        if (xid == null || xid.isBlank()) return;
        RuntimeException failure = null;
        try {
            outbox.resolveGlobalOutcome(xid, JdbcOutbox.GlobalOutcome.COMMITTED,
                    "seata-global-transaction-returned-success");
        } catch (RuntimeException exception) {
            failure = exception;
        }
        try {
            if (productCommitDelivery != null) productCommitDelivery.confirmAfterGlobalCommit(xid);
        } catch (RuntimeException exception) {
            if (failure == null) failure = exception;
            else failure.addSuppressed(exception);
        }
        if (failure != null) throw failure;
    }
}
