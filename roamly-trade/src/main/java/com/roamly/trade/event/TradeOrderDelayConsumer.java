package com.roamly.trade.event;

import com.roamly.trade.service.VoucherOrderExpiryService;

import com.roamly.api.event.DomainEvent;
import com.roamly.infrastructure.event.RocketMqTraceContext;
import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.context.Scope;
import java.time.LocalDateTime;
import java.util.List;
import lombok.extern.slf4j.Slf4j;
import org.apache.rocketmq.client.consumer.listener.ConsumeConcurrentlyContext;
import org.apache.rocketmq.client.consumer.listener.ConsumeConcurrentlyStatus;
import org.apache.rocketmq.client.consumer.listener.MessageListenerConcurrently;
import org.apache.rocketmq.common.message.MessageExt;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/** Validates delayed-close envelopes and acknowledges only after trade consumption has committed. */
@Slf4j
@Component
@ConditionalOnProperty(name = "ray.rocketmq.order-delay-enabled", havingValue = "true")
public final class TradeOrderDelayConsumer implements MessageListenerConcurrently {
    public static final String CONSUMER_GROUP = "roamly-trade-order-delay-consumer";
    public static final int MAX_RECONSUME_TIMES = 3;
    private final VoucherOrderExpiryService expiry;
    private final OpenTelemetry telemetry;
    private final JsonMapper json = JsonMapper.builder().build();

    @Autowired
    public TradeOrderDelayConsumer(VoucherOrderExpiryService expiry, OpenTelemetry telemetry) {
        this.expiry = expiry;
        this.telemetry = telemetry;
    }

    TradeOrderDelayConsumer(VoucherOrderExpiryService expiry) {
        this(expiry, OpenTelemetry.noop());
    }

    /** Returns success only after every single-message batch reaches a committed terminal result. */
    @Override
    public ConsumeConcurrentlyStatus consumeMessage(List<MessageExt> messages,
            ConsumeConcurrentlyContext context) {
        try {
            for (MessageExt message : messages) {
                if (consumeTraced(message) == VoucherOrderExpiryService.ScheduledResult.NOT_DUE) {
                    return ConsumeConcurrentlyStatus.RECONSUME_LATER;
                }
            }
            return ConsumeConcurrentlyStatus.CONSUME_SUCCESS;
        } catch (Exception exception) {
            int retries = messages.isEmpty() ? -1 : messages.getFirst().getReconsumeTimes();
            log.warn("[订单延迟关单] 消息处理失败并保留Broker重试，messageCount={}，reconsumeTimes={}，failureType={}",
                    messages.size(), retries, exception.getClass().getSimpleName());
            return ConsumeConcurrentlyStatus.RECONSUME_LATER;
        }
    }

    private VoucherOrderExpiryService.ScheduledResult consumeTraced(MessageExt message) throws Exception {
        var span = telemetry.getTracer("com.roamly.trade")
                .spanBuilder("process roamly-order-delay")
                .setParent(RocketMqTraceContext.extract(telemetry, message))
                .setSpanKind(SpanKind.CONSUMER)
                .setAttribute("messaging.system", "rocketmq")
                .setAttribute("messaging.destination.name", "roamly-order-delay")
                .setAttribute("messaging.operation.type", "process")
                .startSpan();
        try (Scope ignored = span.makeCurrent()) {
            return consume(message);
        } catch (Exception exception) {
            span.recordException(exception).setStatus(StatusCode.ERROR);
            throw exception;
        } finally {
            span.end();
        }
    }

    private VoucherOrderExpiryService.ScheduledResult consume(MessageExt message) throws Exception {
        if (!TradeOrderEventStore.CLOSE_SCHEDULED_EVENT_TYPE.equals(message.getTags())) {
            throw new IllegalArgumentException("Unexpected order-delay tag");
        }
        DomainEvent event = json.readValue(message.getBody(), DomainEvent.class);
        if (!event.eventId().equals(message.getKeys())
                || !TradeOrderEventStore.CLOSE_SCHEDULED_EVENT_TYPE.equals(event.eventType())
                || !"VoucherOrder".equals(event.aggregateType())
                || !"roamly-trade".equals(event.producerService())) {
            throw new IllegalArgumentException("Invalid order-delay envelope");
        }
        String orderValue = event.payload().path("orderId").asString();
        if (!event.aggregateId().equals(orderValue) || !orderValue.matches("[1-9][0-9]{0,18}")) {
            throw new IllegalArgumentException("Invalid delayed order ID");
        }
        LocalDateTime deliverAt = LocalDateTime.parse(event.payload().path("deliverAt").asString());
        return expiry.closeScheduled(event, Long.valueOf(orderValue), deliverAt);
    }
}
