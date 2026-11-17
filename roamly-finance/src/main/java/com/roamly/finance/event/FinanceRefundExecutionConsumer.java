package com.roamly.finance.event;

import com.roamly.finance.service.FinanceRefundExecutionCoordinator;

import com.roamly.api.event.DomainEvent;
import com.roamly.infrastructure.event.JdbcInbox;
import java.util.List;
import org.apache.rocketmq.client.consumer.listener.ConsumeConcurrentlyContext;
import org.apache.rocketmq.client.consumer.listener.ConsumeConcurrentlyStatus;
import org.apache.rocketmq.client.consumer.listener.MessageListenerConcurrently;
import org.apache.rocketmq.common.message.MessageExt;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.json.JsonMapper;

/** 校验退款执行唤醒并在Inbox提交后调用数据库租约Worker。 */
public final class FinanceRefundExecutionConsumer implements MessageListenerConcurrently {
    public static final int MAX_RECONSUME_TIMES = 3;
    private static final String EVENT_TYPE = "RefundExecutionRequested";
    private static final String CONSUMER = "roamly-finance-refund-execution";
    private static final Logger log = LoggerFactory.getLogger(FinanceRefundExecutionConsumer.class);
    private final JdbcInbox inbox;
    private final FinanceRefundExecutionCoordinator coordinator;
    private final FinanceRefundDeadLetterPublisher deadLetters;
    private final JsonMapper json;

    /** 创建消费、去重、执行与死信适配器。 */
    public FinanceRefundExecutionConsumer(JdbcInbox inbox,
            FinanceRefundExecutionCoordinator coordinator,
            FinanceRefundDeadLetterPublisher deadLetters, JsonMapper json) {
        this.inbox = inbox; this.coordinator = coordinator;
        this.deadLetters = deadLetters; this.json = json;
    }

    /** 只有Inbox提交且租约Worker被唤醒后确认；失败按Broker策略重试。 */
    @Override
    public ConsumeConcurrentlyStatus consumeMessage(List<MessageExt> messages,
            ConsumeConcurrentlyContext context) {
        try {
            for (MessageExt message : messages) consume(message);
            return ConsumeConcurrentlyStatus.CONSUME_SUCCESS;
        } catch (Exception exception) {
            if (messages.size() == 1
                    && messages.getFirst().getReconsumeTimes() >= MAX_RECONSUME_TIMES) {
                try {
                    deadLetters.publish(messages.getFirst(), exception);
                    return ConsumeConcurrentlyStatus.CONSUME_SUCCESS;
                } catch (RuntimeException deadLetterFailure) {
                    log.error("[退款执行] 死信发布失败，原消息继续重试，failureType={}",
                            deadLetterFailure.getClass().getSimpleName());
                }
            }
            return ConsumeConcurrentlyStatus.RECONSUME_LATER;
        }
    }

    private void consume(MessageExt message) throws Exception {
        if (!EVENT_TYPE.equals(message.getTags())) return;
        DomainEvent event = json.readValue(message.getBody(), DomainEvent.class);
        String payloadId = event.payload().path("refundId").asString();
        if (!EVENT_TYPE.equals(event.eventType()) || !"roamly-finance".equals(event.producerService())
                || !"VoucherRefund".equals(event.aggregateType())
                || !event.aggregateId().equals(payloadId) || !payloadId.matches("[1-9][0-9]{0,18}")) {
            throw new IllegalArgumentException("Invalid refund execution event envelope");
        }
        inbox.consume(CONSUMER, event, () -> { });
        // 重复事件也再次唤醒，修复Inbox提交后进程崩溃而尚未领取租约的窗口。
        coordinator.wake(Long.parseLong(payloadId));
    }
}
