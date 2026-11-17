package com.roamly.platform.event;

import com.roamly.platform.realtime.AdminSessionInvalidationFanout;
import com.roamly.platform.service.AuditAppendService;

import com.roamly.api.event.DomainEvent;
import com.roamly.api.identity.AdminSessionInvalidatedEvent;
import com.roamly.api.platform.AuditAppendCommand;
import com.roamly.infrastructure.event.JdbcInbox;
import com.roamly.infrastructure.event.RocketMqTraceContext;
import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.context.Scope;
import java.util.List;
import org.apache.rocketmq.client.consumer.listener.ConsumeConcurrentlyContext;
import org.apache.rocketmq.client.consumer.listener.ConsumeConcurrentlyStatus;
import org.apache.rocketmq.client.consumer.listener.MessageListenerConcurrently;
import org.apache.rocketmq.common.message.MessageExt;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/** 消费白名单审计事实，并将Inbox去重与platform审计追加放在同一本地事务。 */
@Component
@ConditionalOnProperty(name = "ray.rocketmq.audit-consumer-enabled", havingValue = "true")
public final class PlatformAuditEventConsumer implements MessageListenerConcurrently {
    private static final Logger log = LoggerFactory.getLogger(PlatformAuditEventConsumer.class);
    private static final String CONSUMER = "roamly-platform-audit";
    private static final String IDENTITY_PRODUCER = "roamly-identity";
    private static final String PRODUCT_PRODUCER = "roamly-product";
    private static final String TRADE_PRODUCER = "roamly-trade";
    private static final String ADMIN_AUDIT_EVENT_TYPE = "AdminAuditRecorded";
    private static final String OPERATION_AUDIT_EVENT_TYPE = "OperationAuditRecorded";
    private static final String SESSION_EVENT_TYPE = "AdminSessionInvalidated";
    public static final int MAX_RECONSUME_TIMES = 3;
    private final JdbcInbox inbox;
    private final AuditAppendService append;
    private final PlatformAuditDeadLetterPublisher deadLetters;
    private final AdminSessionInvalidationFanout sessionFanout;
    private final OpenTelemetry telemetry;
    private final JsonMapper json = JsonMapper.builder().build();

    @org.springframework.beans.factory.annotation.Autowired
    public PlatformAuditEventConsumer(JdbcInbox inbox, AuditAppendService append,
            PlatformAuditDeadLetterPublisher deadLetters, AdminSessionInvalidationFanout sessionFanout,
            OpenTelemetry telemetry) {
        this.inbox = inbox;
        this.append = append;
        this.deadLetters = deadLetters;
        this.sessionFanout = sessionFanout;
        this.telemetry = telemetry;
    }

    PlatformAuditEventConsumer(JdbcInbox inbox, AuditAppendService append,
            PlatformAuditDeadLetterPublisher deadLetters, AdminSessionInvalidationFanout sessionFanout) {
        this(inbox, append, deadLetters, sessionFanout, OpenTelemetry.noop());
    }

    /** Acknowledges only after the local Inbox and audit fact transaction has committed. */
    @Override
    public ConsumeConcurrentlyStatus consumeMessage(List<MessageExt> messages, ConsumeConcurrentlyContext context) {
        try {
            for (MessageExt message : messages) consumeTraced(message);
            return ConsumeConcurrentlyStatus.CONSUME_SUCCESS;
        } catch (Exception exception) {
            if (messages.size() == 1 && messages.getFirst().getReconsumeTimes() >= MAX_RECONSUME_TIMES) {
                try {
                    deadLetters.publish(messages.getFirst(), exception);
                    log.warn("[平台审计] 消息达到重试上限并已进入死信，eventKey={}，reconsumeTimes={}，failureType={}",
                        messages.getFirst().getKeys(), messages.getFirst().getReconsumeTimes(), exception.getClass().getSimpleName());
                    return ConsumeConcurrentlyStatus.CONSUME_SUCCESS;
                } catch (Exception deadLetterFailure) {
                    log.error("[平台审计] 死信发布失败，原消息继续重试，eventKey={}，failureType={}",
                        messages.getFirst().getKeys(), deadLetterFailure.getClass().getSimpleName());
                    return ConsumeConcurrentlyStatus.RECONSUME_LATER;
                }
            }
            int retries = messages.isEmpty() ? -1 : messages.getFirst().getReconsumeTimes();
            log.warn("[平台审计] RocketMQ消息处理失败，批次将重试，messageCount={}，reconsumeTimes={}，failureType={}",
                messages.size(), retries, exception.getClass().getSimpleName());
            return ConsumeConcurrentlyStatus.RECONSUME_LATER;
        }
    }

    private void consumeTraced(MessageExt message) throws Exception {
        String topic = message.getTopic() == null ? "roamly-domain-event" : message.getTopic();
        var parent = RocketMqTraceContext.extract(telemetry, message);
        var span = telemetry.getTracer("com.roamly.platform")
                .spanBuilder("process " + topic)
                .setParent(parent)
                .setSpanKind(SpanKind.CONSUMER)
                .setAttribute("messaging.system", "rocketmq")
                .setAttribute("messaging.destination.name", topic)
                .setAttribute("messaging.operation.type", "process")
                .startSpan();
        try (Scope ignored = span.makeCurrent()) {
            consume(message);
        } catch (Exception exception) {
            span.recordException(exception).setStatus(StatusCode.ERROR);
            throw exception;
        } finally {
            span.end();
        }
    }

    private void consume(MessageExt message) throws Exception {
        // The domain Topic is shared. Messages tagged for other consumers are successful no-ops here.
        if (!ADMIN_AUDIT_EVENT_TYPE.equals(message.getTags())
                && !OPERATION_AUDIT_EVENT_TYPE.equals(message.getTags())
                && !SESSION_EVENT_TYPE.equals(message.getTags())) return;
        DomainEvent event = json.readValue(message.getBody(), DomainEvent.class);
        if (!message.getTags().equals(event.eventType()) || !validProducer(event))
            throw new IllegalArgumentException("Invalid audit event envelope");
        if (SESSION_EVENT_TYPE.equals(event.eventType())) {
            AdminSessionInvalidatedEvent invalidated = json.treeToValue(event.payload(), AdminSessionInvalidatedEvent.class);
            if (!validAdminId(invalidated.adminId()) || !event.aggregateId().equals(invalidated.adminId())
                    || !java.util.Set.of("LOGOUT", "PASSWORD_CHANGED", "ROLE_CHANGED", "ACCOUNT_DISABLED", "PASSWORD_RESET")
                        .contains(invalidated.reason())) {
                throw new IllegalArgumentException("Invalid admin session event payload");
            }
            inbox.consume(CONSUMER, event, () -> { });
            // Re-publish even for an Inbox duplicate to close the commit-before-fanout crash window.
            sessionFanout.publish(event.eventId(), invalidated.adminId(), invalidated.reason());
            return;
        }
        AuditAppendCommand command = json.treeToValue(event.payload(), AuditAppendCommand.class);
        inbox.consume(CONSUMER, event,
            () -> append.append(event.producerService(), event.eventId(), command));
    }

    private boolean validProducer(DomainEvent event) {
        return (ADMIN_AUDIT_EVENT_TYPE.equals(event.eventType())
                    && IDENTITY_PRODUCER.equals(event.producerService()))
                || (SESSION_EVENT_TYPE.equals(event.eventType())
                    && IDENTITY_PRODUCER.equals(event.producerService()))
                || (OPERATION_AUDIT_EVENT_TYPE.equals(event.eventType())
                    && (PRODUCT_PRODUCER.equals(event.producerService())
                        || TRADE_PRODUCER.equals(event.producerService())));
    }

    private boolean validAdminId(String value) {
        return value != null && value.matches("[1-9][0-9]{0,18}");
    }
}
