package com.roamly.platform;

import com.roamly.api.event.DomainEvent;
import com.roamly.infrastructure.event.JdbcInbox;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import org.apache.rocketmq.client.consumer.listener.ConsumeConcurrentlyContext;
import org.apache.rocketmq.client.consumer.listener.ConsumeConcurrentlyStatus;
import org.apache.rocketmq.client.consumer.listener.MessageListenerConcurrently;
import org.apache.rocketmq.common.message.MessageExt;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 去重消费资源刷新事件，并按管理员权限投递到本实例SSE连接。 */
@Component
@ConditionalOnProperty(name = "ray.rocketmq.realtime-consumer-enabled", havingValue = "true")
public final class PlatformRealtimeEventConsumer implements MessageListenerConcurrently {
    static final int MAX_RECONSUME_TIMES = 3;
    private static final String CONSUMER = "roamly-platform-realtime";
    private static final ZoneId BUSINESS_ZONE = ZoneId.of("Asia/Shanghai");
    private static final Map<String, String> PRODUCERS = Map.of(
        "MERCHANT_REVIEWED", "roamly-merchant",
        "PAYMENT_UPDATED", "roamly-trade",
        "VOUCHER_REDEEMED", "roamly-trade",
        "REDEMPTION_REVERSED", "roamly-trade",
        "REFUND_UPDATED", "roamly-finance",
        "SETTLEMENT_UPDATED", "roamly-finance");
    private static final Logger log = LoggerFactory.getLogger(PlatformRealtimeEventConsumer.class);
    private final JdbcInbox inbox;
    private final RealtimeRefreshFanout fanout;
    private final PlatformRealtimeDeadLetterPublisher deadLetters;
    private final JsonMapper json = JsonMapper.builder().build();

    public PlatformRealtimeEventConsumer(JdbcInbox inbox, RealtimeRefreshFanout fanout,
            PlatformRealtimeDeadLetterPublisher deadLetters) {
        this.inbox = inbox;
        this.fanout = fanout;
        this.deadLetters = deadLetters;
    }

    @Override
    public ConsumeConcurrentlyStatus consumeMessage(List<MessageExt> messages, ConsumeConcurrentlyContext context) {
        try {
            for (MessageExt message : messages) consume(message);
            return ConsumeConcurrentlyStatus.CONSUME_SUCCESS;
        } catch (Exception exception) {
            if (messages.size() == 1 && messages.getFirst().getReconsumeTimes() >= MAX_RECONSUME_TIMES) {
                try {
                    deadLetters.publish(messages.getFirst(), exception);
                    log.warn("[平台实时事件] 消息达到重试上限并进入死信，eventKey={}，failureType={}",
                        messages.getFirst().getKeys(), exception.getClass().getSimpleName());
                    return ConsumeConcurrentlyStatus.CONSUME_SUCCESS;
                } catch (Exception deadLetterFailure) {
                    log.error("[平台实时事件] 死信发布失败，原消息继续重试，eventKey={}，failureType={}",
                        messages.getFirst().getKeys(), deadLetterFailure.getClass().getSimpleName());
                }
            }
            return ConsumeConcurrentlyStatus.RECONSUME_LATER;
        }
    }

    private void consume(MessageExt message) throws Exception {
        DomainEvent event = json.readValue(message.getBody(), DomainEvent.class);
        String expectedProducer = PRODUCERS.get(event.eventType());
        if (expectedProducer == null || !RealtimeRefreshEvent.supports(event.eventType())
                || !event.eventType().equals(message.getTags())
                || !expectedProducer.equals(event.producerService())) {
            throw new IllegalArgumentException("Invalid realtime event envelope");
        }
        JsonNode shopIdValue = event.payload().get("shopId");
        String shopId = shopIdValue == null || shopIdValue.isNull() ? null
            : Long.toString(Long.parseLong(shopIdValue.asString()));
        RealtimeRefreshEvent refresh = RealtimeRefreshEvent.of(event.eventId(), event.eventType(),
            event.aggregateId(), shopId, LocalDateTime.ofInstant(event.occurredAt(), BUSINESS_ZONE));
        inbox.consume(CONSUMER, event, () -> { });
        // Re-publish committed duplicates to cover the Inbox-commit-before-fanout crash window.
        fanout.publish(refresh);
    }
}
