package com.roamly.infrastructure.event;

import com.roamly.api.event.DomainEvent;
import java.nio.charset.StandardCharsets;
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

    /** Creates a transport around an explicitly configured producer; lifecycle remains caller-owned. */
    public RocketMqEventTransport(DefaultMQProducer producer) {
        this(producer, JsonMapper.builder().build());
    }

    /** Creates a transport with an injectable mapper for deterministic protocol tests. */
    public RocketMqEventTransport(DefaultMQProducer producer, JsonMapper json) {
        this.producer = Objects.requireNonNull(producer);
        this.json = Objects.requireNonNull(json);
    }

    /** Publishes the immutable event envelope using eventId as the stable RocketMQ key. */
    @Override
    public void send(JdbcOutbox.Delivery delivery) {
        Objects.requireNonNull(delivery);
        DomainEvent event = delivery.event();
        Message message = new Message(RocketMqTopics.physical(delivery.topic()), event.eventType(),
                json.writeValueAsString(event).getBytes(StandardCharsets.UTF_8));
        message.setKeys(event.eventId());
        message.putUserProperty("ROAMLY_EVENT_ID", event.eventId());
        message.putUserProperty("ROAMLY_EVENT_TYPE", event.eventType());
        message.putUserProperty("ROAMLY_PRODUCER", event.producerService());
        SendResult result;
        try {
            result = producer.send(message);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("RocketMQ event send interrupted", exception);
        } catch (Exception exception) {
            throw new IllegalStateException("RocketMQ event send failed", exception);
        }
        if (result == null || result.getSendStatus() != SendStatus.SEND_OK) {
            throw new IllegalStateException("RocketMQ broker did not accept event");
        }
    }
}
