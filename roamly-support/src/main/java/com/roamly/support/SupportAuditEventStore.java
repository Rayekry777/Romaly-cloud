package com.roamly.support;

import com.roamly.api.event.DomainEvent;
import com.roamly.api.identity.AdminAuthority;
import com.roamly.api.platform.AuditAppendCommand;
import com.roamly.infrastructure.event.JdbcOutbox;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.PlatformTransactionManager;
import tools.jackson.databind.json.JsonMapper;

/** 把客服写操作审计与support业务事实保存在同一本地事务。 */
@Repository
public class SupportAuditEventStore {
    static final String EVENT_TYPE = "OperationAuditRecorded";
    static final String TOPIC = "roamly.domain-event";
    private static final Set<String> ACTIONS = Set.of(
            "CUSTOMER_SERVICE_TICKET_CLAIMED",
            "CUSTOMER_SERVICE_REPLY_CREATED",
            "CUSTOMER_SERVICE_INTERNAL_NOTE_CREATED",
            "CUSTOMER_SERVICE_STATUS_CHANGED",
            "CUSTOMER_SERVICE_TICKET_TRANSFERRED",
            "CUSTOMER_SERVICE_TAGS_REPLACED");
    private final JdbcOutbox outbox;
    private final JsonMapper json = JsonMapper.builder().build();

    @Autowired
    public SupportAuditEventStore(JdbcTemplate jdbc,
            PlatformTransactionManager transactions) {
        this(new JdbcOutbox(jdbc, transactions));
    }

    SupportAuditEventStore(JdbcOutbox outbox) {
        this.outbox = outbox;
    }

    /** 追加已确定成功的管理员客服操作；网络投递始终在提交后执行。 */
    public void append(AdminAuthority authority, String action,
            long ticketId, long aggregateVersion) {
        if (!ACTIONS.contains(action)) {
            throw new IllegalArgumentException("Unsupported support audit action");
        }
        String eventId = UUID.randomUUID().toString();
        var command = new AuditAppendCommand("ADMIN", authority.id(), action,
                "CUSTOMER_SERVICE_TICKET", Long.toString(ticketId),
                "SUCCEEDED", null, eventId);
        outbox.append(new DomainEvent(eventId, EVENT_TYPE,
                "CustomerServiceTicket", Long.toString(ticketId), aggregateVersion,
                Instant.now(), eventId, "roamly-support", json.valueToTree(command)),
                TOPIC, null);
    }
}
