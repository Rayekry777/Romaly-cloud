package com.roamly.identity.event;

import com.roamly.api.event.DomainEvent;
import com.roamly.api.platform.AuditAppendCommand;
import com.roamly.infrastructure.event.JdbcOutbox;
import java.time.Instant;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.*;
import tools.jackson.databind.json.JsonMapper;

/** 独立事务保存已确定结果的审计投递事实，仅使用identity本域Outbox。 */
@Service
public class IdentityAuditWriter {
    public static final String EVENT_TYPE="AdminAuditRecorded";
    private final JdbcOutbox outbox;
    private final JsonMapper json=JsonMapper.builder().build();
    public IdentityAuditWriter(JdbcTemplate jdbc,PlatformTransactionManager manager) { outbox=new JdbcOutbox(jdbc,manager); }

    /** 成功持久化后才具备故障恢复能力；这里不调用平台或第三方。 */
    @Transactional(propagation=Propagation.REQUIRES_NEW)
    public void store(AuditAppendCommand command) {
        String id=UUID.randomUUID().toString();
        outbox.append(new DomainEvent(id,EVENT_TYPE,"AUDIT_COMMAND",id,0,Instant.now(),UUID.randomUUID().toString(),
            "roamly-identity",json.valueToTree(command)),"roamly.domain-event",null);
    }
}
