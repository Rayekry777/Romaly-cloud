package com.roamly.infrastructure.event;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.never;

import com.roamly.api.event.DomainEvent;
import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.api.trace.TraceFlags;
import io.opentelemetry.api.trace.TraceState;
import io.opentelemetry.api.trace.propagation.W3CTraceContextPropagator;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.Scope;
import io.opentelemetry.context.propagation.ContextPropagators;
import java.time.Instant;
import java.time.Duration;
import org.apache.rocketmq.client.producer.DefaultMQProducer;
import org.apache.rocketmq.client.producer.SendResult;
import org.apache.rocketmq.client.producer.SendStatus;
import org.apache.rocketmq.common.message.Message;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.node.JsonNodeFactory;

class RocketMqEventTransportTest {
    @Test
    void propagatesW3cContextWithoutUsingBusinessEnvelopeFields() {
        OpenTelemetry telemetry = OpenTelemetry.propagating(
                ContextPropagators.create(W3CTraceContextPropagator.getInstance()));
        SpanContext span = SpanContext.createFromRemoteParent(
                "0123456789abcdef0123456789abcdef", "0123456789abcdef",
                TraceFlags.getSampled(), TraceState.getDefault());
        Message message = new Message("roamly-domain-event", new byte[0]);

        RocketMqTraceContext.inject(telemetry, message, Context.root().with(Span.wrap(span)));
        var extracted = Span.fromContext(RocketMqTraceContext.extract(telemetry, message)).getSpanContext();

        assertEquals("00-0123456789abcdef0123456789abcdef-0123456789abcdef-01",
                message.getProperty("traceparent"));
        assertEquals(span.getTraceId(), extracted.getTraceId());
        assertEquals(span.getSpanId(), extracted.getSpanId());
        assertTrue(extracted.isRemote());
    }

    @Test
    void sendsEnvelopeWithStableEventKeyAndHeaders() throws Exception {
        DefaultMQProducer producer = mock(DefaultMQProducer.class);
        SendResult accepted = mock(SendResult.class);
        when(accepted.getSendStatus()).thenReturn(SendStatus.SEND_OK);
        when(producer.send(any(Message.class))).thenReturn(accepted);
        OpenTelemetry telemetry = OpenTelemetry.propagating(
                ContextPropagators.create(W3CTraceContextPropagator.getInstance()));
        SpanContext span = SpanContext.createFromRemoteParent(
                "fedcba9876543210fedcba9876543210", "fedcba9876543210",
                TraceFlags.getSampled(), TraceState.getDefault());
        DomainEvent event = new DomainEvent("event-1", "AdminAuditRecorded", "AUDIT_COMMAND", "audit-1", 0,
                Instant.parse("2026-09-26T10:00:00Z"), "trace-1", "roamly-identity", JsonNodeFactory.instance.objectNode());

        try (Scope ignored = Context.root().with(Span.wrap(span)).makeCurrent()) {
            new RocketMqEventTransport(producer, tools.jackson.databind.json.JsonMapper.builder().build(), telemetry)
                    .send(new JdbcOutbox.Delivery(event, "roamly.domain-event", "lease"));
        }

        var captor = org.mockito.ArgumentCaptor.forClass(Message.class);
        verify(producer).send(captor.capture());
        assertEquals("roamly-domain-event", captor.getValue().getTopic());
        assertEquals("event-1", captor.getValue().getKeys());
        assertEquals("event-1", captor.getValue().getProperty("ROAMLY_EVENT_ID"));
        assertEquals("AdminAuditRecorded", captor.getValue().getTags());
        assertEquals("00-fedcba9876543210fedcba9876543210-fedcba9876543210-01",
                captor.getValue().getProperty("traceparent"));
    }

    @Test
    void rejectsBrokerNonAcceptance() throws Exception {
        DefaultMQProducer producer = mock(DefaultMQProducer.class);
        SendResult rejected = mock(SendResult.class);
        when(rejected.getSendStatus()).thenReturn(SendStatus.FLUSH_DISK_TIMEOUT);
        when(producer.send(any(Message.class))).thenReturn(rejected);
        DomainEvent event = new DomainEvent("event-2", "TestEvent", "TEST", "1", 0, Instant.now(), "trace-2",
                "roamly-test", JsonNodeFactory.instance.objectNode());

        assertThrows(IllegalStateException.class,
                () -> new RocketMqEventTransport(producer).send(new JdbcOutbox.Delivery(event, "roamly.domain-event", "lease")));
    }

    @Test
    void sendsScheduledEventWithAbsoluteBrokerDeliveryTimestamp() throws Exception {
        DefaultMQProducer producer = mock(DefaultMQProducer.class);
        SendResult accepted = mock(SendResult.class);
        when(accepted.getSendStatus()).thenReturn(SendStatus.SEND_OK);
        when(producer.send(any(Message.class))).thenReturn(accepted);
        DomainEvent event = new DomainEvent("event-delay", "OrderCloseScheduled", "VoucherOrder", "9001", 0,
                Instant.parse("2026-10-23T08:00:00Z"), "trace-delay", "roamly-trade",
                JsonNodeFactory.instance.objectNode());
        Instant deliverAt = Instant.parse("2026-10-23T08:15:00Z");

        new RocketMqEventTransport(producer).send(
                new JdbcOutbox.Delivery(event, "roamly.order-delay", "lease"), deliverAt);

        var captor = org.mockito.ArgumentCaptor.forClass(Message.class);
        verify(producer).send(captor.capture());
        assertEquals("roamly-order-delay", captor.getValue().getTopic());
        assertEquals(deliverAt.toEpochMilli(), captor.getValue().getDeliverTimeMs());
    }

    @Test
    void mapsOnlyKnownLogicalTopics() throws Exception {
        for (String suffix : new String[]{"domain-event", "order-delay", "refund-execution", "realtime-event", "dead-letter"}) {
            String physical = RocketMqTopics.physical("roamly." + suffix);
            assertEquals("roamly-" + suffix, physical);
            org.apache.rocketmq.client.Validators.checkTopic(physical);
        }
        for (String unknown : new String[]{"other.topic", "roamly-domain-event", "%RETRY%admin", "roamly.domain-event "}) {
            assertThrows(IllegalArgumentException.class, () -> RocketMqTopics.physical(unknown));
        }
        assertThrows(IllegalArgumentException.class, () -> RocketMqTopics.physical(null));
    }

    @Test
    void preservesInterruptionAndRejectsUnknownTopicBeforeSend() throws Exception {
        DefaultMQProducer producer = mock(DefaultMQProducer.class);
        DomainEvent event = new DomainEvent("interrupt", "TestEvent", "TEST", "1", 0, Instant.now(), "trace",
                "roamly-test", JsonNodeFactory.instance.objectNode());
        RocketMqEventTransport transport = new RocketMqEventTransport(producer);
        assertThrows(IllegalArgumentException.class,
                () -> transport.send(new JdbcOutbox.Delivery(event, "%RETRY%admin", "lease")));
        verify(producer, never()).send(any(Message.class));
        when(producer.send(any(Message.class))).thenThrow(new InterruptedException());
        try {
            assertThrows(IllegalStateException.class,
                    () -> transport.send(new JdbcOutbox.Delivery(event, "roamly.domain-event", "lease")));
            assertTrue(Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    void dispatcherConfirmsAcceptedEventAndRetriesTransportFailure() {
        JdbcOutbox outbox = mock(JdbcOutbox.class);
        BrokerEventTransport transport = mock(BrokerEventTransport.class);
        DomainEvent event = new DomainEvent("event-3", "TestEvent", "TEST", "1", 0, Instant.now(), "trace-3",
                "roamly-test", JsonNodeFactory.instance.objectNode());
        JdbcOutbox.Delivery delivery = new JdbcOutbox.Delivery(event, "topic", "lease");
        when(outbox.claim(any(), org.mockito.ArgumentMatchers.eq("roamly-test"), org.mockito.ArgumentMatchers.eq("TestEvent")))
                .thenReturn(delivery).thenReturn(null);
        OutboxDispatcher dispatcher = new OutboxDispatcher(outbox, transport, Duration.ofSeconds(5), Duration.ofSeconds(2));

        assertTrue(dispatcher.dispatchOnce("roamly-test", "TestEvent"));
        verify(transport).send(delivery);
        verify(outbox).confirm(delivery);
        assertEquals(false, dispatcher.dispatchOnce("roamly-test", "TestEvent"));
        verify(outbox, never()).retry(delivery, Duration.ofSeconds(2));
    }

    @Test
    void dispatcherRetriesWhenTransportThrows() {
        JdbcOutbox outbox = mock(JdbcOutbox.class);
        BrokerEventTransport transport = mock(BrokerEventTransport.class);
        DomainEvent event = new DomainEvent("event-4", "TestEvent", "TEST", "1", 0, Instant.now(), "trace-4",
                "roamly-test", JsonNodeFactory.instance.objectNode());
        JdbcOutbox.Delivery delivery = new JdbcOutbox.Delivery(event, "topic", "lease");
        when(outbox.claim(any(), org.mockito.ArgumentMatchers.eq("roamly-test"), org.mockito.ArgumentMatchers.eq("TestEvent")))
                .thenReturn(delivery);
        org.mockito.Mockito.doThrow(new IllegalStateException("broker down")).when(transport).send(delivery);
        OutboxDispatcher dispatcher = new OutboxDispatcher(outbox, transport, Duration.ofSeconds(5), Duration.ofSeconds(2));

        assertTrue(dispatcher.dispatchOnce("roamly-test", "TestEvent"));
        verify(outbox).retry(delivery, Duration.ofSeconds(2));
        verify(outbox, never()).confirm(delivery);
    }
}
