package com.roamly.trade.event;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.roamly.api.event.DomainEvent;
import com.roamly.infrastructure.event.JdbcOutbox;
import com.roamly.infrastructure.event.RocketMqEventTransport;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.node.JsonNodeFactory;

class TradeOrderDelayPublisherTest {
    @Test
    void publishesUsingAbsoluteShanghaiDeadlineAndConfirmsOutbox() {
        JdbcOutbox outbox = mock(JdbcOutbox.class);
        RocketMqEventTransport transport = mock(RocketMqEventTransport.class);
        var payload = JsonNodeFactory.instance.objectNode()
                .put("orderId", "9001").put("deliverAt", "2026-10-23T16:15");
        DomainEvent event = new DomainEvent("delay-1", "OrderCloseScheduled", "VoucherOrder", "9001",
                0, Instant.parse("2026-10-23T08:00:00Z"), "trace", "roamly-trade", payload);
        JdbcOutbox.Delivery delivery = new JdbcOutbox.Delivery(event, "roamly.order-delay", "lease");
        when(outbox.claim(Duration.ofSeconds(30), "roamly-trade", "OrderCloseScheduled"))
                .thenReturn(delivery);
        when(outbox.confirm(delivery)).thenReturn(true);

        var result = new TradeOrderDelayPublisher(outbox, transport).publishNext();

        assertEquals(TradeOrderDelayPublisher.PublishResult.CONFIRMED, result);
        verify(transport).send(delivery, Instant.parse("2026-10-23T08:15:00Z"));
        verify(outbox).confirm(delivery);
    }

    @Test
    void malformedScheduleRetainsOriginalEventForRetry() {
        JdbcOutbox outbox = mock(JdbcOutbox.class);
        RocketMqEventTransport transport = mock(RocketMqEventTransport.class);
        var payload = JsonNodeFactory.instance.objectNode()
                .put("orderId", "other").put("deliverAt", "2026-10-23T16:15");
        DomainEvent event = new DomainEvent("delay-2", "OrderCloseScheduled", "VoucherOrder", "9002",
                0, Instant.parse("2026-10-23T08:00:00Z"), "trace", "roamly-trade", payload);
        JdbcOutbox.Delivery delivery = new JdbcOutbox.Delivery(event, "roamly.order-delay", "lease");
        when(outbox.claim(Duration.ofSeconds(30), "roamly-trade", "OrderCloseScheduled"))
                .thenReturn(delivery);

        assertEquals(TradeOrderDelayPublisher.PublishResult.RETAINED,
                new TradeOrderDelayPublisher(outbox, transport).publishNext());
        verify(outbox).retry(delivery, Duration.ofSeconds(5));
    }

    @Test
    void failureCodesDoNotExposeTransportMessages() {
        assertEquals("BROKER_NOT_ACCEPTED", TradeOrderDelayPublisher.failureCode(
                new IllegalStateException("RocketMQ broker did not accept event")));
        assertEquals("PRODUCER_NOT_RUNNING", TradeOrderDelayPublisher.failureCode(
                new IllegalStateException("The producer service state not OK, CREATE_JUST")));
        assertEquals("CLIENT_17", TradeOrderDelayPublisher.failureCode(
                new IllegalStateException("RocketMQ event send failed",
                        new org.apache.rocketmq.client.exception.MQClientException(17, "secret-bearing"))));
    }
}
