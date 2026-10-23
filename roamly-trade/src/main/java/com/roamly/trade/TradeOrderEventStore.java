package com.roamly.trade;

import com.roamly.api.event.DomainEvent;
import com.roamly.infrastructure.event.JdbcOutbox;
import java.time.Clock;
import java.time.Instant;
import java.util.UUID;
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
    static final String DOMAIN_TOPIC = "roamly.domain-event";
    static final String ORDER_DELAY_TOPIC = "roamly.order-delay";
    private final JdbcOutbox outbox;
    private final JsonMapper json;
    private final Clock clock;

    @Autowired
    public TradeOrderEventStore(JdbcTemplate jdbc, PlatformTransactionManager transactions,
            JsonMapper json, Clock clock) {
        this(new JdbcOutbox(jdbc, transactions), json, clock);
    }

    TradeOrderEventStore(JdbcOutbox outbox, JsonMapper json, Clock clock) {
        this.outbox = outbox;
        this.json = json;
        this.clock = clock;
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
        var schedule = json.createObjectNode()
                .put("orderId", order.id().toString())
                .put("deliverAt", order.paymentExpireTime().toString());
        outbox.append(new DomainEvent(UUID.randomUUID().toString(), CLOSE_SCHEDULED_EVENT_TYPE,
                "VoucherOrder", order.id().toString(), 0, Instant.now(clock), traceId,
                "roamly-trade", schedule), ORDER_DELAY_TOPIC, xid);
    }

    /** 将不可变关单事实与订单状态保存在同一trade事务。 */
    public void appendClosed(VoucherOrderSnapshot order, String traceId, String xid) {
        String eventId = UUID.randomUUID().toString();
        var payload = json.createObjectNode()
                .put("orderId", order.id().toString())
                .put("userId", order.userId().toString())
                .put("productId", order.productId().toString())
                .put("shopId", order.shopId().toString())
                .put("quantity", order.quantity())
                .put("status", "CANCELED")
                .put("reason", "PAYMENT_EXPIRED");
        outbox.append(new DomainEvent(eventId, CLOSED_EVENT_TYPE, "VoucherOrder", order.id().toString(),
                1, Instant.now(clock), traceId, "roamly-trade", payload), DOMAIN_TOPIC, xid);
    }

    /** 全局事务切面正常返回是本次请求可用的明确提交证据。 */
    public void markGlobalCommitted(String xid) {
        if (xid == null || xid.isBlank()) return;
        outbox.resolveGlobalOutcome(xid, JdbcOutbox.GlobalOutcome.COMMITTED,
                "seata-global-transaction-returned-success");
    }
}
