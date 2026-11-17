package com.roamly.identity.event;

import com.roamly.api.event.DomainEvent;
import com.roamly.api.identity.AdminSessionInvalidatedEvent;
import com.roamly.infrastructure.event.JdbcOutbox;
import java.time.Instant;
import java.util.UUID;
import java.util.Set;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/** 将管理员会话失效事实写入identity本地Outbox。 */
@Repository
public class IdentityAdminSessionEventStore {
    public static final String EVENT_TYPE = "AdminSessionInvalidated";
    static final String TOPIC = "roamly.domain-event";
    private static final Set<String> REASONS = Set.of(
        "LOGOUT", "PASSWORD_CHANGED", "ROLE_CHANGED", "ACCOUNT_DISABLED", "PASSWORD_RESET");
    private final JdbcOutbox outbox;
    private final TransactionTemplate transaction;
    private final JsonMapper json = JsonMapper.builder().build();

    @org.springframework.beans.factory.annotation.Autowired
    public IdentityAdminSessionEventStore(JdbcTemplate jdbc, PlatformTransactionManager transactions) {
        this(new JdbcOutbox(jdbc, transactions), new TransactionTemplate(transactions));
    }

    IdentityAdminSessionEventStore(JdbcOutbox outbox, TransactionTemplate transaction) {
        this.outbox = outbox;
        this.transaction = transaction;
    }

    /** 有业务事务时与业务状态同成同败；注销等无事务动作使用独立短事务。 */
    public void append(Long adminId, long aggregateVersion, String reason) {
        if (adminId == null || adminId <= 0 || aggregateVersion < 0 || !REASONS.contains(reason)) {
            throw new IllegalArgumentException("Invalid admin session aggregate");
        }
        AdminSessionInvalidatedEvent payload = new AdminSessionInvalidatedEvent(adminId.toString(), reason);
        Runnable append = () -> {
            String eventId = UUID.randomUUID().toString();
            outbox.append(new DomainEvent(eventId, EVENT_TYPE, "AdminSession", adminId.toString(),
                aggregateVersion, Instant.now(), UUID.randomUUID().toString(), "roamly-identity",
                json.valueToTree(payload)), TOPIC, null);
        };
        if (TransactionSynchronizationManager.isActualTransactionActive()) append.run();
        else transaction.executeWithoutResult(ignored -> append.run());
    }
}
