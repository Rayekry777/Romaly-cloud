package com.roamly.identity.event;

import com.roamly.api.platform.AuditAppendCommand;
import com.roamly.clients.platform.PlatformAuditClient;
import com.roamly.infrastructure.event.JdbcOutbox;
import com.roamly.infrastructure.event.RocketMqEventTransport;
import feign.FeignException;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.apache.rocketmq.client.producer.DefaultMQProducer;
import org.apache.rocketmq.client.exception.MQClientException;
import io.opentelemetry.api.OpenTelemetry;
import tools.jackson.databind.json.JsonMapper;

/** 发布已提交的identity审计、会话失效与注册事实Outbox；网络调用不持有数据库事务或租约行锁。 */
@Slf4j
@Service
public class IdentityAuditPublisher {
    private static final String[] ROCKET_MQ_EVENT_TYPES = {
        IdentityAuditWriter.EVENT_TYPE,
        IdentityAdminSessionEventStore.EVENT_TYPE,
        OutboxConsumerRegistrationEvents.EVENT_TYPE
    };
    private final JdbcOutbox outbox;
    private final PlatformAuditClient client;
    private final RocketMqEventTransport rocketMq;
    private final String transport;
    private final AtomicInteger nextRocketMqEventType = new AtomicInteger();
    private final JsonMapper json=JsonMapper.builder().build();
    @org.springframework.beans.factory.annotation.Autowired
    public IdentityAuditPublisher(JdbcTemplate jdbc,PlatformTransactionManager manager,PlatformAuditClient client,
            org.springframework.beans.factory.ObjectProvider<DefaultMQProducer> producer,
            org.springframework.beans.factory.ObjectProvider<OpenTelemetry> telemetry,
            @org.springframework.beans.factory.annotation.Value("${ray.audit.transport:http}") String transport) {
        this.outbox=new JdbcOutbox(jdbc,manager);this.client=client;this.transport=transport;
        DefaultMQProducer available=producer.getIfAvailable();
        OpenTelemetry tracing=telemetry.getIfAvailable(OpenTelemetry::noop);
        this.rocketMq=available == null ? null
                : new RocketMqEventTransport(available,JsonMapper.builder().build(),tracing);
    }
    IdentityAuditPublisher(JdbcOutbox outbox,PlatformAuditClient client) { this.outbox=outbox;this.client=client;this.rocketMq=null;this.transport="http"; }
    IdentityAuditPublisher(JdbcOutbox outbox, PlatformAuditClient client, RocketMqEventTransport rocketMq) {
        this.outbox=outbox;this.client=client;this.rocketMq=rocketMq;this.transport="rocketmq";
    }
    /** 领取一个本服务事件，并返回调度器可观测的投递结果。 */
    public PublishResult publishNextResult() {
        var delivery="rocketmq".equalsIgnoreCase(transport)
            ? claimNextRocketMqEvent()
            : outbox.claim(Duration.ofSeconds(30),"roamly-identity",IdentityAuditWriter.EVENT_TYPE);
        if(delivery==null) return PublishResult.EMPTY;
        try {
            if ("rocketmq".equalsIgnoreCase(transport)) {
                if (rocketMq == null) throw new IllegalStateException("RocketMQ audit transport is unavailable");
                rocketMq.send(delivery);
                if(!outbox.confirm(delivery)) {
                    log.warn("[身份事件] RocketMQ回执租约已失效，eventId={}",delivery.event().eventId());
                    return PublishResult.RETAINED;
                }
                return PublishResult.CONFIRMED;
            }
            var command=json.treeToValue(delivery.event().payload(),AuditAppendCommand.class);
            String trace="00-"+UUID.randomUUID().toString().replace("-","")+"-1234567890abcdef-01";
            var receipt=client.append(delivery.event().eventId(),command,delivery.event().traceId(),trace);
            if(receipt==null || receipt.auditId()==null || !receipt.auditId().matches("[1-9][0-9]{0,18}"))
                throw new IllegalStateException("Invalid audit receipt");
            if(!outbox.confirm(delivery)) {
                log.warn("[身份事件] 回执租约已失效，eventId={}",delivery.event().eventId());
                return PublishResult.RETAINED;
            }
            return PublishResult.CONFIRMED;
        } catch(RuntimeException exception) {
            int status=exception instanceof FeignException feign ? feign.status():-1;
            boolean rejected=status>=400 && status<500 && status!=429 && status!=404;
            outbox.retry(delivery,Duration.ofSeconds(rejected?3600:5));
            Throwable cause=exception.getCause();
            Throwable root=cause;
            while(root != null && root.getCause() != null && root.getCause() != root) root=root.getCause();
            int responseCode=cause instanceof MQClientException mq ? mq.getResponseCode():-1;
            log.warn("[身份事件] 投递保留待重试，eventId={}，status={}，requiresReview={}，failureType={}，causeType={}，rootCauseType={}，responseCode={}",
                    delivery.event().eventId(),status,rejected,exception.getClass().getSimpleName(),
                    cause == null ? "none" : cause.getClass().getSimpleName(),
                    root == null ? "none" : root.getClass().getSimpleName(),responseCode);
            return PublishResult.RETAINED;
        }
    }

    /** 轮转三类事件的领取起点；单类事件内部仍由Outbox按创建时间FIFO选择。 */
    private JdbcOutbox.Delivery claimNextRocketMqEvent() {
        int start=Math.floorMod(nextRocketMqEventType.getAndIncrement(),ROCKET_MQ_EVENT_TYPES.length);
        for(int offset=0;offset<ROCKET_MQ_EVENT_TYPES.length;offset++) {
            String eventType=ROCKET_MQ_EVENT_TYPES[(start+offset)%ROCKET_MQ_EVENT_TYPES.length];
            JdbcOutbox.Delivery delivery=outbox.claim(Duration.ofSeconds(30),"roamly-identity",eventType);
            if(delivery!=null) return delivery;
        }
        return null;
    }

    /** 兼容既有调度与测试：有事件被领取即返回true。 */
    public boolean publishNext() { return publishNextResult() != PublishResult.EMPTY; }

    /** 单条Outbox投递结果，不暴露事件载荷或凭据。 */
    public enum PublishResult { EMPTY, CONFIRMED, RETAINED }
}
