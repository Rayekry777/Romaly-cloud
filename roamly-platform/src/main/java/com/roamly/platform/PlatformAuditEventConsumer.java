package com.roamly.platform;

import com.roamly.api.event.DomainEvent;
import com.roamly.api.platform.AuditAppendCommand;
import com.roamly.infrastructure.event.JdbcInbox;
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

/** Consumes identity audit facts and commits Inbox de-duplication with the platform audit append. */
@Component
@ConditionalOnProperty(name = "ray.rocketmq.audit-consumer-enabled", havingValue = "true")
public final class PlatformAuditEventConsumer implements MessageListenerConcurrently {
    private static final Logger log = LoggerFactory.getLogger(PlatformAuditEventConsumer.class);
    private static final String CONSUMER = "roamly-platform-audit";
    private static final String PRODUCER = "roamly-identity";
    private static final String EVENT_TYPE = "AdminAuditRecorded";
    static final int MAX_RECONSUME_TIMES = 3;
    private final JdbcInbox inbox;
    private final AuditAppendService append;
    private final PlatformAuditDeadLetterPublisher deadLetters;
    private final JsonMapper json = JsonMapper.builder().build();

    public PlatformAuditEventConsumer(JdbcInbox inbox, AuditAppendService append,
            PlatformAuditDeadLetterPublisher deadLetters) {
        this.inbox = inbox;
        this.append = append;
        this.deadLetters = deadLetters;
    }

    /** Acknowledges only after the local Inbox and audit fact transaction has committed. */
    @Override
    public ConsumeConcurrentlyStatus consumeMessage(List<MessageExt> messages, ConsumeConcurrentlyContext context) {
        try {
            for (MessageExt message : messages) consume(message);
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

    private void consume(MessageExt message) throws Exception {
        // The domain Topic is shared. Messages tagged for other consumers are successful no-ops here.
        if (!EVENT_TYPE.equals(message.getTags())) return;
        DomainEvent event = json.readValue(message.getBody(), DomainEvent.class);
        if (!EVENT_TYPE.equals(event.eventType()) || !PRODUCER.equals(event.producerService()))
            throw new IllegalArgumentException("Invalid identity audit event envelope");
        AuditAppendCommand command = json.treeToValue(event.payload(), AuditAppendCommand.class);
        inbox.consume(CONSUMER, event,
            () -> append.append("roamly-identity-audit", event.eventId(), command));
    }
}
