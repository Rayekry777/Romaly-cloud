package com.roamly.platform.event;

import org.apache.rocketmq.client.producer.DefaultMQProducer;
import org.apache.rocketmq.client.producer.SendResult;
import org.apache.rocketmq.client.producer.SendStatus;
import org.apache.rocketmq.common.message.Message;
import org.apache.rocketmq.common.message.MessageExt;

/** Publishes an exhausted audit delivery to the fixed dead-letter topic without changing its event identity. */
public final class PlatformAuditDeadLetterPublisher {
    private static final String TOPIC = "roamly-dead-letter";
    private final DefaultMQProducer producer;

    public PlatformAuditDeadLetterPublisher(DefaultMQProducer producer) {
        this.producer = producer;
    }

    /** Copies the original body and event key; successful return means the broker accepted the dead letter. */
    public void publish(MessageExt original, Throwable failure) {
        Message message = new Message(TOPIC, "PlatformAuditFailed", original.getBody());
        if (original.getKeys() != null && !original.getKeys().isBlank()) message.setKeys(original.getKeys());
        message.putUserProperty("ROAMLY_ORIGINAL_TOPIC", original.getTopic());
        message.putUserProperty("ROAMLY_ORIGINAL_TAGS", original.getTags() == null ? "" : original.getTags());
        message.putUserProperty("ROAMLY_CONSUMER", "roamly-platform-audit");
        message.putUserProperty("ROAMLY_FAILURE_TYPE", failure.getClass().getSimpleName());
        SendResult result;
        try {
            result = producer.send(message);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Dead-letter publish interrupted", exception);
        } catch (Exception exception) {
            throw new IllegalStateException("Dead-letter publish failed", exception);
        }
        if (result == null || result.getSendStatus() != SendStatus.SEND_OK)
            throw new IllegalStateException("Dead-letter broker acknowledgement failed");
    }
}
