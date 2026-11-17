package com.roamly.platform.event;

import org.apache.rocketmq.client.producer.DefaultMQProducer;
import org.apache.rocketmq.client.producer.SendResult;
import org.apache.rocketmq.client.producer.SendStatus;
import org.apache.rocketmq.common.message.Message;
import org.apache.rocketmq.common.message.MessageExt;

/** 将无法解析的实时刷新消息写入固定死信主题并保留原事件标识。 */
public final class PlatformRealtimeDeadLetterPublisher {
    private static final String TOPIC = "roamly-dead-letter";
    private final DefaultMQProducer producer;

    public PlatformRealtimeDeadLetterPublisher(DefaultMQProducer producer) {
        this.producer = producer;
    }

    public void publish(MessageExt original, Throwable failure) {
        Message message = new Message(TOPIC, "PlatformRealtimeFailed", original.getBody());
        if (original.getKeys() != null && !original.getKeys().isBlank()) message.setKeys(original.getKeys());
        message.putUserProperty("ROAMLY_ORIGINAL_TOPIC", original.getTopic());
        message.putUserProperty("ROAMLY_ORIGINAL_TAGS", original.getTags() == null ? "" : original.getTags());
        message.putUserProperty("ROAMLY_CONSUMER", "roamly-platform-realtime");
        message.putUserProperty("ROAMLY_FAILURE_TYPE", failure.getClass().getSimpleName());
        SendResult result;
        try {
            result = producer.send(message);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Realtime dead-letter publish interrupted", exception);
        } catch (Exception exception) {
            throw new IllegalStateException("Realtime dead-letter publish failed", exception);
        }
        if (result == null || result.getSendStatus() != SendStatus.SEND_OK) {
            throw new IllegalStateException("Realtime dead-letter broker acknowledgement failed");
        }
    }
}
