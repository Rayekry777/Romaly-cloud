package com.roamly.product.event;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.inOrder;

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

    @Test
    void publishesDiscoverySnapshotAfterAuditQueueIsEmpty() {
        JdbcOutbox outbox = mock(JdbcOutbox.class);
        RocketMqEventTransport transport = mock(RocketMqEventTransport.class);
        JdbcOutbox.Delivery delivery = delivery();
        when(outbox.claim(any(), org.mockito.ArgumentMatchers.eq("roamly-product"),
                org.mockito.ArgumentMatchers.eq(ProductAuditEventStore.EVENT_TYPE))).thenReturn(null);
        when(outbox.claim(any(), org.mockito.ArgumentMatchers.eq("roamly-product"),
                org.mockito.ArgumentMatchers.eq(ProductAuditEventStore.DISCOVERY_EVENT_TYPE)))
                .thenReturn(delivery);
        when(outbox.confirm(delivery)).thenReturn(true);

        assertEquals(ProductAuditPublisher.PublishResult.CONFIRMED,
                new ProductAuditPublisher(outbox, transport).publishNext());

        verify(transport).send(delivery);
    }

    @Test
    void alternatesAuditAndDiscoveryWhenBothQueuesStayBusy() {
        JdbcOutbox outbox = mock(JdbcOutbox.class);
        RocketMqEventTransport transport = mock(RocketMqEventTransport.class);
        JdbcOutbox.Delivery audit = delivery(ProductAuditEventStore.EVENT_TYPE, "audit-event");
        JdbcOutbox.Delivery discovery = delivery(ProductAuditEventStore.DISCOVERY_EVENT_TYPE,
                "discovery-event");
        when(outbox.claim(any(), org.mockito.ArgumentMatchers.eq("roamly-product"),
                org.mockito.ArgumentMatchers.eq(ProductAuditEventStore.EVENT_TYPE))).thenReturn(audit);
        when(outbox.claim(any(), org.mockito.ArgumentMatchers.eq("roamly-product"),
                org.mockito.ArgumentMatchers.eq(ProductAuditEventStore.DISCOVERY_EVENT_TYPE))).thenReturn(discovery);
        when(outbox.confirm(audit)).thenReturn(true);
        when(outbox.confirm(discovery)).thenReturn(true);
        var publisher = new ProductAuditPublisher(outbox, transport);

        assertEquals(ProductAuditPublisher.PublishResult.CONFIRMED, publisher.publishNext());
        assertEquals(ProductAuditPublisher.PublishResult.CONFIRMED, publisher.publishNext());

        var ordered = inOrder(transport);
        ordered.verify(transport).send(audit);
        ordered.verify(transport).send(discovery);
    }

    private JdbcOutbox.Delivery delivery() {
        return delivery(ProductAuditEventStore.EVENT_TYPE, "event-product");
    }

    private JdbcOutbox.Delivery delivery(String eventType, String eventId) {
        var payload = JsonMapper.builder().build().createObjectNode().put("result", "SUCCEEDED");
        var event = new DomainEvent(eventId, eventType,
                "VoucherProduct", "41", 0, Instant.now(), "trace-product", "roamly-product", payload);
        return new JdbcOutbox.Delivery(event, "roamly.domain-event", "lease-product");
    }

    private JdbcOutbox.Delivery eqDelivery(JdbcOutbox.Delivery delivery) {
        return org.mockito.ArgumentMatchers.eq(delivery);
    }
}
