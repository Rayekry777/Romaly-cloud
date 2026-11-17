package com.roamly.discovery.event;

import com.roamly.discovery.service.DiscoveryProductProjectionWriter;

import com.roamly.api.discovery.DiscoveryProductSnapshot;
import com.roamly.api.event.DomainEvent;
import com.roamly.infrastructure.event.JdbcInbox;
import java.util.List;
import lombok.extern.slf4j.Slf4j;
import org.apache.rocketmq.client.consumer.listener.ConsumeConcurrentlyContext;
import org.apache.rocketmq.client.consumer.listener.ConsumeConcurrentlyStatus;
import org.apache.rocketmq.client.consumer.listener.MessageListenerConcurrently;
import org.apache.rocketmq.common.message.MessageExt;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/** Consumes committed full product snapshots with local Inbox deduplication and version fencing. */
@Slf4j
@Component
@ConditionalOnProperty(name = "ray.discovery.events.enabled", havingValue = "true")
public class DiscoveryProductEventConsumer implements MessageListenerConcurrently {
    public static final String EVENT_TYPE = "ProductDiscoveryChanged";
    static final String PRODUCER = "roamly-product";
    static final String CONSUMER = "roamly-discovery-product";
    public static final int MAX_RECONSUME_TIMES = 5;
    private final JdbcInbox inbox;
    private final DiscoveryProductProjectionWriter projections;
    private final DiscoveryDeadLetterPublisher deadLetters;
    private final JsonMapper json = JsonMapper.builder().build();

    public DiscoveryProductEventConsumer(JdbcInbox inbox,
            DiscoveryProductProjectionWriter projections,
            DiscoveryDeadLetterPublisher deadLetters) {
        this.inbox = inbox;
        this.projections = projections;
        this.deadLetters = deadLetters;
    }

    /** Acknowledges only after Inbox and the projection effect commit in one local transaction. */
    @Override
    public ConsumeConcurrentlyStatus consumeMessage(List<MessageExt> messages,
            ConsumeConcurrentlyContext context) {
        try {
            for (MessageExt message : messages) consume(message);
            return ConsumeConcurrentlyStatus.CONSUME_SUCCESS;
        } catch (RuntimeException exception) {
            if (messages.size() == 1
                    && messages.getFirst().getReconsumeTimes() >= MAX_RECONSUME_TIMES) {
                try {
                    deadLetters.publish(messages.getFirst(), CONSUMER, exception);
                    log.warn("[发现商品投影] 消息达到重试上限并已进入死信，eventKey={}，reconsumeTimes={}，failureType={}",
                            messages.getFirst().getKeys(), messages.getFirst().getReconsumeTimes(),
                            exception.getClass().getSimpleName());
                    return ConsumeConcurrentlyStatus.CONSUME_SUCCESS;
                } catch (RuntimeException deadLetterFailure) {
                    log.error("[发现商品投影] 死信发布失败，原消息继续重试，eventKey={}，failureType={}",
                            messages.getFirst().getKeys(), deadLetterFailure.getClass().getSimpleName());
                    return ConsumeConcurrentlyStatus.RECONSUME_LATER;
                }
            }
            int retries = messages.isEmpty() ? -1 : messages.getFirst().getReconsumeTimes();
            log.warn("[发现商品投影] 消息处理失败并等待Broker重试，messageCount={}，reconsumeTimes={}，failureType={}",
                    messages.size(), retries, exception.getClass().getSimpleName());
            return ConsumeConcurrentlyStatus.RECONSUME_LATER;
        }
    }

    private void consume(MessageExt message) {
        if (!EVENT_TYPE.equals(message.getTags())) return;
        DomainEvent event = json.readValue(message.getBody(), DomainEvent.class);
        if (!EVENT_TYPE.equals(event.eventType()) || !PRODUCER.equals(event.producerService())
                || !"VoucherProduct".equals(event.aggregateType())
                || !event.aggregateId().matches("[1-9][0-9]{0,18}")) {
            throw new IllegalArgumentException("Invalid product discovery event envelope");
        }
        DiscoveryProductSnapshot snapshot = json.treeToValue(event.payload(), DiscoveryProductSnapshot.class);
        validate(event, snapshot);
        inbox.consume(CONSUMER, event, () -> projections.apply(snapshot));
    }

    private void validate(DomainEvent event, DiscoveryProductSnapshot value) {
        if (!event.aggregateId().equals(Long.toString(value.productId()))
                || event.aggregateVersion() != value.aggregateVersion()
                || value.productId() < 1 || value.shopId() < 1
                || value.productType() == null || value.productType().isBlank()
                || value.reviewStatus() == null || value.reviewStatus().isBlank()
                || value.soldCount() < 0 || value.availableStock() < 0
                || value.aggregateVersion() < 0 || value.occurredAt() == null) {
            throw new IllegalArgumentException("Invalid product discovery event payload");
        }
    }
}
