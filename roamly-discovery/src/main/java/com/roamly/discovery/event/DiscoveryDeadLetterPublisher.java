package com.roamly.discovery.event;

import org.apache.rocketmq.client.producer.DefaultMQProducer;
import org.apache.rocketmq.client.producer.SendResult;
import org.apache.rocketmq.client.producer.SendStatus;
import org.apache.rocketmq.common.message.Message;
import org.apache.rocketmq.common.message.MessageExt;

/** 将达到重试上限的发现投影消息写入固定死信主题，并保留原始事件标识和路由。 */
public final class DiscoveryDeadLetterPublisher {
    static final String TOPIC = "roamly-dead-letter";
    static final String TAG = "DiscoveryProjectionFailed";
    private final DefaultMQProducer producer;

    public DiscoveryDeadLetterPublisher(DefaultMQProducer producer) {
        this.producer = producer;
    }

    /** Broker确认死信后返回；失败时抛出异常，让原消息继续重试。 */
    public void publish(MessageExt original, String consumer, Throwable failure) {
        Message message = new Message(TOPIC, TAG, original.getBody());
        if (original.getKeys() != null && !original.getKeys().isBlank()) {
            message.setKeys(original.getKeys());
        }
        message.putUserProperty("ROAMLY_ORIGINAL_TOPIC", original.getTopic());
        message.putUserProperty("ROAMLY_ORIGINAL_TAGS",
                original.getTags() == null ? "" : original.getTags());
        message.putUserProperty("ROAMLY_CONSUMER", consumer);
        message.putUserProperty("ROAMLY_FAILURE_TYPE", failure.getClass().getSimpleName());
        SendResult result;
        try {
            result = producer.send(message);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Discovery dead-letter publish interrupted", exception);
        } catch (Exception exception) {
            throw new IllegalStateException("Discovery dead-letter publish failed", exception);
        }
        if (result == null || result.getSendStatus() != SendStatus.SEND_OK) {
            throw new IllegalStateException("Discovery dead-letter broker acknowledgement failed");
        }
    }
}
