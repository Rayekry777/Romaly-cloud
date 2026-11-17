package com.roamly.platform.event;

import com.roamly.platform.realtime.RealtimeRefreshFanout;

import com.roamly.api.event.DomainEvent;
import com.roamly.infrastructure.event.JdbcInbox;
import com.roamly.infrastructure.event.RocketMqTraceContext;
import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.context.Scope;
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
    public static final int MAX_RECONSUME_TIMES = 3;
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
    private final OpenTelemetry telemetry;
    private final JsonMapper json = JsonMapper.builder().build();

    @org.springframework.beans.factory.annotation.Autowired
    public PlatformRealtimeEventConsumer(JdbcInbox inbox, RealtimeRefreshFanout fanout,
            PlatformRealtimeDeadLetterPublisher deadLetters, OpenTelemetry telemetry) {
        this.inbox = inbox;
        this.fanout = fanout;
        this.deadLetters = deadLetters;
        this.telemetry = telemetry;
    }

    PlatformRealtimeEventConsumer(JdbcInbox inbox, RealtimeRefreshFanout fanout,
            PlatformRealtimeDeadLetterPublisher deadLetters) {
        this(inbox, fanout, deadLetters, OpenTelemetry.noop());
    }

    @Override
    public ConsumeConcurrentlyStatus consumeMessage(List<MessageExt> messages, ConsumeConcurrentlyContext context) {
        try {
            for (MessageExt message : messages) consumeTraced(message);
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

    private void consumeTraced(MessageExt message) throws Exception {
        String topic = message.getTopic() == null ? "roamly-realtime-event" : message.getTopic();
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
