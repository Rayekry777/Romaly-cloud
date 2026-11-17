package com.roamly.identity.event;

import com.roamly.api.event.DomainEvent;
import com.roamly.infrastructure.event.JdbcOutbox;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import tools.jackson.databind.json.JsonMapper;

/** Appends registration to identity's own Outbox while the account transaction remains active. */
@Service
public class OutboxConsumerRegistrationEvents implements ConsumerRegistrationEvents {
    public static final String EVENT_TYPE = "UserRegistered";
    private final JdbcOutbox outbox;
    private final JsonMapper json=JsonMapper.builder().build();
    public OutboxConsumerRegistrationEvents(JdbcTemplate jdbc,PlatformTransactionManager manager) {
        outbox=new JdbcOutbox(jdbc,manager);
    }
    /** A registration is a local identity transaction; downstream consumers are notified only after commit. */
    @Override public void registered(Long userId) {
        String traceId=null;
        if(RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes request)
            traceId=request.getRequest().getHeader("X-Roamly-Request-Id");
        if(traceId==null || !traceId.matches("[A-Za-z0-9._:-]{1,128}")) traceId=UUID.randomUUID().toString();
        outbox.append(new DomainEvent(UUID.randomUUID().toString(),EVENT_TYPE,"User",userId.toString(),1,
            Instant.now(),traceId,"roamly-identity",json.valueToTree(Map.of("userId",userId.toString()))),
            "roamly.domain-event",null);
    }
}
