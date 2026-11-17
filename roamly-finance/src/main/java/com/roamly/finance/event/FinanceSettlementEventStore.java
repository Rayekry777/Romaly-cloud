package com.roamly.finance.event;

import com.roamly.finance.repository.FinanceSettlementCommandRepository;

import com.roamly.api.event.DomainEvent;
import com.roamly.infrastructure.event.JdbcOutbox;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.PlatformTransactionManager;
import tools.jackson.databind.json.JsonMapper;

/** 将已落库结算终态与实时刷新写入finance本地Outbox。 */
@Repository
public class FinanceSettlementEventStore {
    private final JdbcOutbox outbox;
    private final JsonMapper json;

    public FinanceSettlementEventStore(JdbcTemplate jdbc, PlatformTransactionManager transactions,
            JsonMapper json) {
        this.outbox = new JdbcOutbox(jdbc, transactions); this.json = json;
    }

    public void appendResult(FinanceSettlementCommandRepository.SettlementBatch batch,
            String status, String failureReason, LocalDateTime occurredAt) {
        var now = occurredAt.toInstant(ZoneOffset.ofHours(8));
        int version = batch.version() + 1;
        String traceId = UUID.randomUUID().toString().replace("-", "");
        var payload = json.createObjectNode().put("settlementId", Long.toString(batch.id()))
                .put("shopId", Long.toString(batch.shopId()))
                .put("settlementDate", batch.settlementDate().toString())
                .put("totalAmount", batch.totalAmount()).put("status", status);
        if (failureReason != null) payload.put("failureReason", failureReason);
        outbox.append(new DomainEvent(UUID.randomUUID().toString(), "SettlementStatusChanged",
                "SettlementBatch", Long.toString(batch.id()), version, now, traceId,
                "roamly-finance", payload), "roamly.domain-event", null);
        var realtime = json.createObjectNode().put("event", "SETTLEMENT_UPDATED")
                .put("settlementId", Long.toString(batch.id()))
                .put("shopId", Long.toString(batch.shopId()));
        outbox.append(new DomainEvent(UUID.randomUUID().toString(), "SETTLEMENT_UPDATED",
                "SettlementBatch", Long.toString(batch.id()), version, now, traceId,
                "roamly-finance", realtime), "roamly.realtime-event", null);
    }
}
