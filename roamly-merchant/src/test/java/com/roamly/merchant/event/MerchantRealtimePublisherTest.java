package com.roamly.merchant.event;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.roamly.api.event.DomainEvent;
import com.roamly.infrastructure.event.JdbcOutbox;
import com.roamly.infrastructure.event.RocketMqEventTransport;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.node.JsonNodeFactory;

class MerchantRealtimePublisherTest {
    private final JdbcOutbox outbox = mock(JdbcOutbox.class);
    private final RocketMqEventTransport transport = mock(RocketMqEventTransport.class);
    private final MerchantRealtimePublisher publisher = new MerchantRealtimePublisher(outbox, transport);
    private final JdbcOutbox.Delivery delivery = new JdbcOutbox.Delivery(
        new DomainEvent("event-1", "MERCHANT_REVIEWED", "Shop", "30", 3, Instant.now(),
            "request-1", "roamly-merchant", JsonNodeFactory.instance.objectNode()),
        "roamly.realtime-event", "lease-1");

    @Test void confirmsOnlyAfterBrokerAcceptance() {
        when(outbox.claim(any(), eq("roamly-merchant"), eq("MERCHANT_REVIEWED"))).thenReturn(delivery);
        when(outbox.confirm(delivery)).thenReturn(true);

        assertEquals(MerchantRealtimePublisher.PublishResult.CONFIRMED, publisher.publishNextResult());

        var order = inOrder(transport, outbox);
        order.verify(transport).send(delivery);
        order.verify(outbox).confirm(delivery);
        verify(outbox, never()).retry(any(), any());
    }

    @Test void retainsSameDeliveryWhenBrokerFails() {
        when(outbox.claim(any(), eq("roamly-merchant"), eq("MERCHANT_REVIEWED"))).thenReturn(delivery);
        doThrow(new IllegalStateException("broker unavailable")).when(transport).send(delivery);

        assertEquals(MerchantRealtimePublisher.PublishResult.RETAINED, publisher.publishNextResult());

        verify(outbox).retry(delivery, Duration.ofSeconds(5));
        verify(outbox, never()).confirm(any());
    }

    @Test void returnsFalseWithoutCommittedEvent() {
        assertEquals(MerchantRealtimePublisher.PublishResult.EMPTY, publisher.publishNextResult());
        verifyNoInteractions(transport);
    }

    @Test void retainsDeliveryWhenConfirmationLeaseIsLost() {
        when(outbox.claim(any(), eq("roamly-merchant"), eq("MERCHANT_REVIEWED"))).thenReturn(delivery);
        when(outbox.confirm(delivery)).thenReturn(false);

        assertEquals(MerchantRealtimePublisher.PublishResult.RETAINED, publisher.publishNextResult());

        verify(transport).send(delivery);
        verify(outbox).confirm(delivery);
    }
}
