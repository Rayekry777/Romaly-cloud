package com.roamly.trade.event;

import com.roamly.api.event.DomainEvent;
import com.roamly.api.platform.AuditAppendCommand;
import com.roamly.infrastructure.event.JdbcOutbox;
import java.time.Clock;
import java.time.Instant;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.PlatformTransactionManager;
import tools.jackson.databind.json.JsonMapper;

/** trade审计仅写本地Outbox，不在业务事务中发送消息或调用platform。 */
@Repository
public class TradeAuditEventStore {
    static final String EVENT_TYPE = "OperationAuditRecorded";
    static final String TOPIC = "roamly.domain-event";
    private final JdbcOutbox outbox;
    private final Clock clock;
    private final JsonMapper json = JsonMapper.builder().build();

    @org.springframework.beans.factory.annotation.Autowired
    public TradeAuditEventStore(JdbcTemplate jdbc, PlatformTransactionManager transactions, Clock clock) {
        this(new JdbcOutbox(jdbc, transactions), clock);
    }

    TradeAuditEventStore(JdbcOutbox outbox, Clock clock) { this.outbox = outbox; this.clock = clock; }

    /** 记录成功或回滚结果，只保存固定原因，不包含备注正文、Token或当前账号资料。 */
    public void appendNote(String actorId, long redemptionId, String result, String reason, String traceId) {
        String eventId = UUID.randomUUID().toString();
        String trace = traceId == null || traceId.isBlank() ? eventId : traceId;
        var command = new AuditAppendCommand("MERCHANT", actorId, "REDEMPTION_NOTE_UPDATED",
                "VOUCHER_REDEMPTION", Long.toString(redemptionId), result, reason, trace);
        outbox.append(new DomainEvent(eventId, EVENT_TYPE, "VoucherRedemption", Long.toString(redemptionId),
                0, Instant.now(clock), trace, "roamly-trade", json.valueToTree(command)), TOPIC, null);
    }
}
