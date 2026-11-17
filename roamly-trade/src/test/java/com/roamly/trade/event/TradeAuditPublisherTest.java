package com.roamly.trade.event;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.roamly.api.event.DomainEvent;
import com.roamly.infrastructure.event.JdbcOutbox;
import com.roamly.infrastructure.event.RocketMqEventTransport;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/** 独立审计发布器不能领取订单延迟事实，发送失败保留原事件和租约。 */
class TradeAuditPublisherTest {
    private final JdbcOutbox outbox = mock(JdbcOutbox.class);
    private final RocketMqEventTransport transport = mock(RocketMqEventTransport.class);
    private final TradeAuditPublisher publisher = new TradeAuditPublisher(outbox, transport);

    @Test void emptyClaimsOnlyTradeOperationAudits() {
        assertEquals(TradeAuditPublisher.PublishResult.EMPTY, publisher.publishNext());
        verify(outbox).claim(Duration.ofSeconds(30), "roamly-trade", "OperationAuditRecorded");
        verifyNoInteractions(transport);
    }

    @Test void confirmsOnlyAfterBrokerSend() {
        var delivery = delivery("roamly.domain-event");
        when(outbox.claim(any(), any(), any())).thenReturn(delivery);
        when(outbox.confirm(delivery)).thenReturn(true);
        assertEquals(TradeAuditPublisher.PublishResult.CONFIRMED, publisher.publishNext());
        var ordered = inOrder(transport, outbox);
        ordered.verify(transport).send(delivery); ordered.verify(outbox).confirm(delivery);
        verify(outbox, never()).retry(any(), any());
    }

    @Test void brokerRejectionRetainsSameEventIdAndFencesRetryWithExistingLease() {
        var delivery = delivery("roamly.domain-event");
        when(outbox.claim(any(), any(), any())).thenReturn(delivery);
        doThrow(new IllegalStateException("broker unavailable")).when(transport).send(delivery);
        assertEquals(TradeAuditPublisher.PublishResult.RETAINED, publisher.publishNext());
        verify(outbox).retry(delivery, Duration.ofSeconds(5)); verify(outbox, never()).confirm(any());
    }

    @Test void expiredLeaseAfterBrokerAcceptanceDoesNotConfirmOrRegenerateEvent() {
        var delivery = delivery("roamly.domain-event");
        when(outbox.claim(any(), any(), any())).thenReturn(delivery);
        assertEquals(TradeAuditPublisher.PublishResult.RETAINED, publisher.publishNext());
        verify(transport).send(delivery); verify(outbox).confirm(delivery); verify(outbox, never()).retry(any(), any());
    }

    @Test void incorrectlyStoredDelayTopicIsNeverSentByAuditCredentials() {
        var delivery = delivery("roamly.order-delay");
        when(outbox.claim(any(), any(), any())).thenReturn(delivery);
        assertEquals(TradeAuditPublisher.PublishResult.RETAINED, publisher.publishNext());
        verifyNoInteractions(transport); verify(outbox).retry(delivery, Duration.ofSeconds(5));
        verify(outbox, never()).confirm(any());
    }

    private JdbcOutbox.Delivery delivery(String topic) {
        var event = new DomainEvent("note-event", "OperationAuditRecorded", "VoucherRedemption", "9", 0,
                Instant.now(), "trace", "roamly-trade", JsonMapper.builder().build().createObjectNode());
        return new JdbcOutbox.Delivery(event, topic, "note-lease");
    }
}
