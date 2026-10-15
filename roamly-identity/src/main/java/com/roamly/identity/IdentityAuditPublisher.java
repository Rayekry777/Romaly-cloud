package com.roamly.identity;

import com.roamly.api.platform.AuditAppendCommand;
import com.roamly.clients.PlatformAuditClient;
import com.roamly.infrastructure.event.JdbcOutbox;
import com.roamly.infrastructure.event.RocketMqEventTransport;
import feign.FeignException;
import java.time.Duration;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.apache.rocketmq.client.producer.DefaultMQProducer;
import tools.jackson.databind.json.JsonMapper;

/** 发布已提交的identity审计与会话失效Outbox；网络调用不持有数据库事务或租约行锁。 */
@Slf4j
@Service
public class IdentityAuditPublisher {
    private final JdbcOutbox outbox;
    private final PlatformAuditClient client;
    private final RocketMqEventTransport rocketMq;
    private final String transport;
    private final JsonMapper json=JsonMapper.builder().build();
    @org.springframework.beans.factory.annotation.Autowired
    public IdentityAuditPublisher(JdbcTemplate jdbc,PlatformTransactionManager manager,PlatformAuditClient client,
            org.springframework.beans.factory.ObjectProvider<DefaultMQProducer> producer,
            @org.springframework.beans.factory.annotation.Value("${ray.audit.transport:http}") String transport) {
        this.outbox=new JdbcOutbox(jdbc,manager);this.client=client;this.transport=transport;
        this.rocketMq=producer.getIfAvailable() == null ? null : new RocketMqEventTransport(producer.getIfAvailable());
    }
    IdentityAuditPublisher(JdbcOutbox outbox,PlatformAuditClient client) { this.outbox=outbox;this.client=client;this.rocketMq=null;this.transport="http"; }
    IdentityAuditPublisher(JdbcOutbox outbox, PlatformAuditClient client, RocketMqEventTransport rocketMq) {
        this.outbox=outbox;this.client=client;this.rocketMq=rocketMq;this.transport="rocketmq";
    }
    /** 领取一个本服务事件；只有HTTP合法回执或Broker SEND_OK及当前租约才能确认。 */
    public boolean publishNext() {
        var delivery=outbox.claim(Duration.ofSeconds(30),"roamly-identity",IdentityAuditWriter.EVENT_TYPE);
        if(delivery==null && "rocketmq".equalsIgnoreCase(transport)) {
            delivery=outbox.claim(Duration.ofSeconds(30),"roamly-identity",IdentityAdminSessionEventStore.EVENT_TYPE);
        }
        if(delivery==null) return false;
        try {
            if ("rocketmq".equalsIgnoreCase(transport)) {
                if (rocketMq == null) throw new IllegalStateException("RocketMQ audit transport is unavailable");
                rocketMq.send(delivery);
                if(!outbox.confirm(delivery)) log.warn("[管理审计] RocketMQ回执租约已失效，eventId={}",delivery.event().eventId());
                return true;
            }
            var command=json.treeToValue(delivery.event().payload(),AuditAppendCommand.class);
            String trace="00-"+UUID.randomUUID().toString().replace("-","")+"-1234567890abcdef-01";
            var receipt=client.append(delivery.event().eventId(),command,delivery.event().traceId(),trace);
            if(receipt==null || receipt.auditId()==null || !receipt.auditId().matches("[1-9][0-9]{0,18}"))
                throw new IllegalStateException("Invalid audit receipt");
            if(!outbox.confirm(delivery)) log.warn("[管理审计] 回执租约已失效，eventId={}",delivery.event().eventId());
        } catch(RuntimeException exception) {
            int status=exception instanceof FeignException feign ? feign.status():-1;
            boolean rejected=status>=400 && status<500 && status!=429 && status!=404;
            outbox.retry(delivery,Duration.ofSeconds(rejected?3600:5));
            log.warn("[管理审计] 投递保留待重试，eventId={}，status={}，requiresReview={}",delivery.event().eventId(),status,rejected);
        }
        return true;
    }
}
