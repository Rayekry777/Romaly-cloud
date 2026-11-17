package com.roamly.finance.event;

import org.apache.rocketmq.client.producer.DefaultMQProducer;
import org.apache.rocketmq.client.producer.SendStatus;
import org.apache.rocketmq.common.message.Message;
import org.apache.rocketmq.common.message.MessageExt;

/** 将耗尽重试的退款唤醒投递到固定死信Topic并保留原事件身份。 */
public final class FinanceRefundDeadLetterPublisher {
    private final DefaultMQProducer producer;

    public FinanceRefundDeadLetterPublisher(DefaultMQProducer producer) { this.producer = producer; }

    /** Broker确认后才允许原消息确认消费。 */
    public void publish(MessageExt original, Throwable failure) {
        Message message = new Message("roamly-dead-letter", "RefundExecutionWakeupFailed",
                original.getBody());
        if (original.getKeys() != null) message.setKeys(original.getKeys());
        message.putUserProperty("ROAMLY_ORIGINAL_TOPIC", original.getTopic());
        message.putUserProperty("ROAMLY_CONSUMER", "roamly-finance-refund-execution");
        message.putUserProperty("ROAMLY_FAILURE_TYPE", failure.getClass().getSimpleName());
        try {
            var result = producer.send(message);
            if (result == null || result.getSendStatus() != SendStatus.SEND_OK) {
                throw new IllegalStateException("Dead-letter broker acknowledgement failed");
            }
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Dead-letter publish interrupted", exception);
        } catch (Exception exception) {
            throw new IllegalStateException("Dead-letter publish failed", exception);
        }
    }
}
