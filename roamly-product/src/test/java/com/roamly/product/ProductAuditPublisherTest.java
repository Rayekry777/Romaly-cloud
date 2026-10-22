package com.roamly.product;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.roamly.api.event.DomainEvent;
import com.roamly.infrastructure.event.JdbcOutbox;
import com.roamly.infrastructure.event.RocketMqEventTransport;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class ProductAuditPublisherTest {
    @Test
    void confirmsOnlyAfterBrokerAcceptsEvent() {
        JdbcOutbox outbox = mock(JdbcOutbox.class);
        RocketMqEventTransport transport = mock(RocketMqEventTransport.class);
        JdbcOutbox.Delivery delivery = delivery();
        when(outbox.claim(any(), any(), any())).thenReturn(delivery);
        when(outbox.confirm(delivery)).thenReturn(true);

        assertEquals(ProductAuditPublisher.PublishResult.CONFIRMED,
                new ProductAuditPublisher(outbox, transport).publishNext());

        verify(transport).send(delivery);
        verify(outbox).confirm(delivery);
    }

    @Test
    void brokerFailureRetainsSameDeliveryForRetry() {
        JdbcOutbox outbox = mock(JdbcOutbox.class);
        RocketMqEventTransport transport = mock(RocketMqEventTransport.class);
        JdbcOutbox.Delivery delivery = delivery();
        when(outbox.claim(any(), any(), any())).thenReturn(delivery);
        doThrow(new IllegalStateException("unavailable")).when(transport).send(delivery);

        assertEquals(ProductAuditPublisher.PublishResult.RETAINED,
                new ProductAuditPublisher(outbox, transport).publishNext());

        verify(outbox).retry(eqDelivery(delivery), any());
    }

    private JdbcOutbox.Delivery delivery() {
        var payload = JsonMapper.builder().build().createObjectNode().put("result", "SUCCEEDED");
        var event = new DomainEvent("event-product", ProductAuditEventStore.EVENT_TYPE,
                "VoucherProduct", "41", 0, Instant.now(), "trace-product", "roamly-product", payload);
        return new JdbcOutbox.Delivery(event, "roamly.domain-event", "lease-product");
    }

    private JdbcOutbox.Delivery eqDelivery(JdbcOutbox.Delivery delivery) {
        return org.mockito.ArgumentMatchers.eq(delivery);
    }
}
