package com.roamly.infrastructure.event;

import com.roamly.api.event.DomainEvent;
import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.Scope;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Objects;
import org.apache.rocketmq.client.producer.DefaultMQProducer;
import org.apache.rocketmq.client.producer.SendResult;
import org.apache.rocketmq.client.producer.SendStatus;
import org.apache.rocketmq.common.message.Message;
import tools.jackson.databind.json.JsonMapper;

/** RocketMQ 5.3.1 transport for committed Outbox events; no database or business transaction is joined. */
public final class RocketMqEventTransport implements BrokerEventTransport {
    private final DefaultMQProducer producer;
    private final JsonMapper json;
    private final OpenTelemetry telemetry;

    /** Creates a transport around an explicitly configured producer; lifecycle remains caller-owned. */
    public RocketMqEventTransport(DefaultMQProducer producer) {
        this(producer, JsonMapper.builder().build(), OpenTelemetry.noop());
    }

    /** Creates a transport with an injectable mapper for deterministic protocol tests. */
    public RocketMqEventTransport(DefaultMQProducer producer, JsonMapper json) {
        this(producer, json, OpenTelemetry.noop());
    }

    /** Creates a trace-aware transport; trace context is carried only in RocketMQ user properties. */
    public RocketMqEventTransport(DefaultMQProducer producer, JsonMapper json, OpenTelemetry telemetry) {
        this.producer = Objects.requireNonNull(producer);
        this.json = Objects.requireNonNull(json);
        this.telemetry = Objects.requireNonNull(telemetry);
    }

    /** Publishes the immutable event envelope using eventId as the stable RocketMQ key. */
    @Override
    public void send(JdbcOutbox.Delivery delivery) {
        send(delivery, null);
    }

    /** Publishes one event for broker delivery at the supplied absolute timestamp. */
    public void send(JdbcOutbox.Delivery delivery, Instant deliverAt) {
        Objects.requireNonNull(delivery);
        DomainEvent event = delivery.event();
        String topic = RocketMqTopics.physical(delivery.topic());
        Message message = new Message(topic, event.eventType(),
                json.writeValueAsString(event).getBytes(StandardCharsets.UTF_8));
        message.setKeys(event.eventId());
        message.putUserProperty("ROAMLY_EVENT_ID", event.eventId());
        message.putUserProperty("ROAMLY_EVENT_TYPE", event.eventType());
        message.putUserProperty("ROAMLY_PRODUCER", event.producerService());
        if (deliverAt != null) message.setDeliverTimeMs(deliverAt.toEpochMilli());
        var span = telemetry.getTracer("com.roamly.infrastructure.event")
                .spanBuilder("publish " + topic)
                .setSpanKind(SpanKind.PRODUCER)
                .setAttribute("messaging.system", "rocketmq")
                .setAttribute("messaging.destination.name", topic)
                .setAttribute("messaging.operation.type", "publish")
                .startSpan();
        SendResult result;
        try (Scope ignored = span.makeCurrent()) {
            RocketMqTraceContext.inject(telemetry, message, Context.current());
            result = producer.send(message);
            if (result == null || result.getSendStatus() != SendStatus.SEND_OK) {
                throw new IllegalStateException("RocketMQ broker did not accept event");
            }
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            span.recordException(exception).setStatus(StatusCode.ERROR);
            throw new IllegalStateException("RocketMQ event send interrupted", exception);
        } catch (IllegalStateException exception) {
            span.recordException(exception).setStatus(StatusCode.ERROR);
            throw exception;
        } catch (Exception exception) {
            span.recordException(exception).setStatus(StatusCode.ERROR);
            throw new IllegalStateException("RocketMQ event send failed", exception);
        } finally {
            span.end();
        }
    }
}
