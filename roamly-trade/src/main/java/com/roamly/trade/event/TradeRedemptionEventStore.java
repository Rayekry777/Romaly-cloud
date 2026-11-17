package com.roamly.trade.event;

import com.roamly.trade.repository.TradeRedemptionRepository;

import com.roamly.api.event.DomainEvent;
import com.roamly.infrastructure.event.JdbcOutbox;
import java.time.Clock;
import java.time.Instant;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.PlatformTransactionManager;
import tools.jackson.databind.json.JsonMapper;

/** 将核销领域事实和实时刷新意图写入trade本地Outbox。 */
@Repository
public class TradeRedemptionEventStore {
    private final JdbcOutbox outbox;
    private final JsonMapper json;
    private final Clock clock;
    public TradeRedemptionEventStore(JdbcTemplate jdbc, PlatformTransactionManager transactions,
            JsonMapper json, Clock clock) {
        this.outbox = new JdbcOutbox(jdbc, transactions); this.json = json; this.clock = clock;
    }
    public void append(TradeRedemptionRepository.Redemption redemption, int remaining,
            int aggregateVersion, String traceId, String xid) {
        var payload = json.createObjectNode().put("redemptionId", Long.toString(redemption.id()))
                .put("voucherId", Long.toString(redemption.voucherId()))
                .put("orderId", Long.toString(redemption.orderId()))
                .put("shopId", Long.toString(redemption.shopId()))
                .put("remainingUseCount", remaining).put("status", redemption.status());
        outbox.append(new DomainEvent(UUID.randomUUID().toString(), "VoucherRedeemed",
                "UserVoucher", Long.toString(redemption.voucherId()), aggregateVersion, Instant.now(clock),
                traceId, "roamly-trade", payload), "roamly.domain-event", xid);
        var realtime = json.createObjectNode().put("event", "VOUCHER_REDEEMED")
                .put("redemptionId", Long.toString(redemption.id()))
                .put("shopId", Long.toString(redemption.shopId()));
        outbox.append(new DomainEvent(UUID.randomUUID().toString(), "VOUCHER_REDEEMED",
                "VoucherRedemption", Long.toString(redemption.id()), 1, Instant.now(clock),
                traceId, "roamly-trade", realtime), "roamly.realtime-event", xid);
    }

    /** 将撤销事实与券状态恢复保存在同一trade本地/Seata分支。 */
    public void appendReversed(TradeRedemptionRepository.Redemption redemption, int remaining,
            int aggregateVersion, String traceId, String xid) {
        var payload = json.createObjectNode().put("redemptionId", Long.toString(redemption.id()))
                .put("voucherId", Long.toString(redemption.voucherId()))
                .put("orderId", Long.toString(redemption.orderId()))
                .put("shopId", Long.toString(redemption.shopId()))
                .put("remainingUseCount", remaining).put("status", "REVERSED");
        outbox.append(new DomainEvent(UUID.randomUUID().toString(), "VoucherRedemptionReversed",
                "UserVoucher", Long.toString(redemption.voucherId()), aggregateVersion,
                Instant.now(clock), traceId, "roamly-trade", payload), "roamly.domain-event", xid);
        var realtime = json.createObjectNode().put("event", "REDEMPTION_REVERSED")
                .put("redemptionId", Long.toString(redemption.id()))
                .put("shopId", Long.toString(redemption.shopId()));
        outbox.append(new DomainEvent(UUID.randomUUID().toString(), "REDEMPTION_REVERSED",
                "VoucherRedemption", Long.toString(redemption.id()), 2, Instant.now(clock),
                traceId, "roamly-trade", realtime), "roamly.realtime-event", xid);
    }
    public void markGlobalCommitted(String xid) {
        if (xid != null && !xid.isBlank()) outbox.resolveGlobalOutcome(xid,
                JdbcOutbox.GlobalOutcome.COMMITTED, "seata-global-transaction-returned-success");
    }
}
