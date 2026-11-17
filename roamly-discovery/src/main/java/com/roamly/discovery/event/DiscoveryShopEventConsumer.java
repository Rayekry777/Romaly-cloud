package com.roamly.discovery.event;

import com.roamly.discovery.service.DiscoveryShopProjectionWriter;

import com.roamly.api.discovery.DiscoveryShopSnapshot;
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

/** 消费merchant已提交完整门店快照，并以Inbox和投影同事务去重。 */
@Slf4j
@Component
@ConditionalOnProperty(name = "ray.discovery.shop-events.enabled", havingValue = "true")
public class DiscoveryShopEventConsumer implements MessageListenerConcurrently {
    public static final String EVENT_TYPE = "ShopDiscoveryChanged";
    static final String PRODUCER = "roamly-merchant";
    static final String CONSUMER = "roamly-discovery-shop";
    public static final int MAX_RECONSUME_TIMES = 5;
    private final JdbcInbox inbox;
    private final DiscoveryShopProjectionWriter projections;
    private final DiscoveryDeadLetterPublisher deadLetters;
    private final JsonMapper json = JsonMapper.builder().build();

    public DiscoveryShopEventConsumer(JdbcInbox inbox, DiscoveryShopProjectionWriter projections,
            DiscoveryDeadLetterPublisher deadLetters) {
        this.inbox = inbox;
        this.projections = projections;
        this.deadLetters = deadLetters;
    }

    /** 仅在Inbox与投影效果共同提交后确认消息。 */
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
                    log.warn("[发现门店投影] 消息达到重试上限并已进入死信，eventKey={}，reconsumeTimes={}，failureType={}",
                            messages.getFirst().getKeys(), messages.getFirst().getReconsumeTimes(),
                            exception.getClass().getSimpleName());
                    return ConsumeConcurrentlyStatus.CONSUME_SUCCESS;
                } catch (RuntimeException deadLetterFailure) {
                    log.error("[发现门店投影] 死信发布失败，原消息继续重试，eventKey={}，failureType={}",
                            messages.getFirst().getKeys(), deadLetterFailure.getClass().getSimpleName());
                    return ConsumeConcurrentlyStatus.RECONSUME_LATER;
                }
            }
            int retries = messages.isEmpty() ? -1 : messages.getFirst().getReconsumeTimes();
            log.warn("[发现门店投影] 消息处理失败并等待Broker重试，messageCount={}，reconsumeTimes={}，failureType={}",
                    messages.size(), retries, exception.getClass().getSimpleName());
            return ConsumeConcurrentlyStatus.RECONSUME_LATER;
        }
    }

    private void consume(MessageExt message) {
        if (!EVENT_TYPE.equals(message.getTags())) return;
        DomainEvent event = json.readValue(message.getBody(), DomainEvent.class);
        if (!EVENT_TYPE.equals(event.eventType()) || !PRODUCER.equals(event.producerService())
                || !"Shop".equals(event.aggregateType())
                || !event.aggregateId().matches("[1-9][0-9]{0,18}")) {
            throw new IllegalArgumentException("Invalid shop discovery event envelope");
        }
        DiscoveryShopSnapshot snapshot = json.treeToValue(event.payload(), DiscoveryShopSnapshot.class);
        validate(event, snapshot);
        inbox.consume(CONSUMER, event, () -> projections.apply(snapshot));
    }

    private void validate(DomainEvent event, DiscoveryShopSnapshot value) {
        if (!event.aggregateId().equals(Long.toString(value.shopId()))
                || event.aggregateVersion() != value.aggregateVersion()
                || value.shopId() < 1 || value.typeId() < 1
                || (value.categoryId() != 1 && value.categoryId() != 2)
                || value.name() == null || value.name().isBlank()
                || value.categoryName() == null || value.categoryName().isBlank()
                || value.typeName() == null || value.typeName().isBlank()
                || value.cityCode() == null || value.cityCode().isBlank()
                || value.address() == null || value.address().isBlank()
                || value.status() == null || value.status().isBlank()
                || value.sold() < 0 || value.comments() < 0 || value.score() < 0 || value.score() > 50
                || value.aggregateVersion() < 0 || value.occurredAt() == null) {
            throw new IllegalArgumentException("Invalid shop discovery event payload");
        }
    }
}
