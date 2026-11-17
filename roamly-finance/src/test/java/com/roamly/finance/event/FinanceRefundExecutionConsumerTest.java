package com.roamly.finance.event;

import com.roamly.finance.service.FinanceRefundExecutionCoordinator;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.roamly.api.event.DomainEvent;
import com.roamly.infrastructure.event.JdbcInbox;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import org.apache.rocketmq.client.consumer.listener.ConsumeConcurrentlyStatus;
import org.apache.rocketmq.common.message.MessageExt;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/** 固定退款唤醒信封白名单、Inbox重复恢复窗口和失败重试。 */
class FinanceRefundExecutionConsumerTest {
    private final JdbcInbox inbox = mock(JdbcInbox.class);
    private final FinanceRefundExecutionCoordinator coordinator =
            mock(FinanceRefundExecutionCoordinator.class);
    private final FinanceRefundDeadLetterPublisher deadLetters =
            mock(FinanceRefundDeadLetterPublisher.class);
    private final JsonMapper json = JsonMapper.builder().build();
    private final FinanceRefundExecutionConsumer consumer =
            new FinanceRefundExecutionConsumer(inbox, coordinator, deadLetters, json);

    @Test void duplicateInboxEventStillWakesDatabaseLeaseRecovery() {
        MessageExt message = message("roamly-finance", "91");
        when(inbox.consume(eq("roamly-finance-refund-execution"), any(), any()))
                .thenReturn(false);

        assertEquals(ConsumeConcurrentlyStatus.CONSUME_SUCCESS,
                consumer.consumeMessage(List.of(message), null));
        verify(coordinator).wake(91L);
    }

    @Test void invalidProducerRetriesWithoutWakingWorker() {
        MessageExt message = message("roamly-trade", "91");
        assertEquals(ConsumeConcurrentlyStatus.RECONSUME_LATER,
                consumer.consumeMessage(List.of(message), null));
    }

    private MessageExt message(String producer, String refundId) {
        var payload = json.createObjectNode().put("refundId", refundId);
        var event = new DomainEvent("event-91", "RefundExecutionRequested",
                "VoucherRefund", refundId, 4, Instant.parse("2026-10-27T04:00:00Z"),
                "trace-91", producer, payload);
        MessageExt message = new MessageExt();
        message.setTopic("roamly-refund-execution");
        message.setTags("RefundExecutionRequested");
        message.setKeys("event-91");
        message.setBody(json.writeValueAsString(event).getBytes(StandardCharsets.UTF_8));
        return message;
    }
}
