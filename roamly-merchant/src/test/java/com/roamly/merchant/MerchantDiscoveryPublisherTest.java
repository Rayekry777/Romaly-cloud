package com.roamly.merchant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.ray.service.impl.MerchantDiscoveryEventStore;
import com.roamly.api.event.DomainEvent;
import com.roamly.infrastructure.event.JdbcOutbox;
import com.roamly.infrastructure.event.RocketMqEventTransport;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class MerchantDiscoveryPublisherTest {
    private final JdbcOutbox outbox = mock(JdbcOutbox.class);
    private final RocketMqEventTransport transport = mock(RocketMqEventTransport.class);
    private final MerchantDiscoveryPublisher publisher = new MerchantDiscoveryPublisher(outbox, transport);

    @Test
    void claimsOnlyShopDiscoveryEventsAndConfirmsAfterSend() {
        JdbcOutbox.Delivery delivery = delivery("event-1");
        when(outbox.claim(any(), eq("roamly-merchant"),
                eq(MerchantDiscoveryEventStore.EVENT_TYPE))).thenReturn(delivery);
        when(outbox.confirm(delivery)).thenReturn(true);

        assertEquals(MerchantDiscoveryPublisher.PublishResult.CONFIRMED, publisher.publishNext());

        verify(transport).send(delivery);
        verify(outbox).confirm(delivery);
    }

    @Test
    void retainsOriginalEventWhenBrokerSendFails() {
        JdbcOutbox.Delivery delivery = delivery("event-2");
        when(outbox.claim(any(), eq("roamly-merchant"),
                eq(MerchantDiscoveryEventStore.EVENT_TYPE))).thenReturn(delivery);
        org.mockito.Mockito.doThrow(new IllegalStateException("broker unavailable"))
                .when(transport).send(delivery);

        assertEquals(MerchantDiscoveryPublisher.PublishResult.RETAINED, publisher.publishNext());

        verify(outbox).retry(eq(delivery), any());
    }

    private JdbcOutbox.Delivery delivery(String eventId) {
        var event = new DomainEvent(eventId, MerchantDiscoveryEventStore.EVENT_TYPE, "Shop", "30",
                4, Instant.now(), "trace", "roamly-merchant",
                JsonMapper.builder().build().createObjectNode());
        return new JdbcOutbox.Delivery(event, "roamly.domain-event", "lease");
    }
}
