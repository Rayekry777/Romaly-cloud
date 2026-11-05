package com.roamly.discovery;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.roamly.api.discovery.DiscoveryProductSnapshot;
import com.roamly.api.event.DomainEvent;
import com.roamly.infrastructure.event.JdbcInbox;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import org.apache.rocketmq.client.consumer.listener.ConsumeConcurrentlyStatus;
import org.apache.rocketmq.common.message.MessageExt;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class DiscoveryProductEventConsumerTest {
    private final JsonMapper json = JsonMapper.builder().build();
    private final JdbcInbox inbox = mock(JdbcInbox.class);
    private final DiscoveryProductProjectionWriter writer = mock(DiscoveryProductProjectionWriter.class);
    private final DiscoveryProductEventConsumer consumer = new DiscoveryProductEventConsumer(inbox, writer);

    @Test
    void commitsSnapshotThroughInboxAndIgnoresUnrelatedTags() throws Exception {
        when(inbox.consume(eq(DiscoveryProductEventConsumer.CONSUMER), any(), any()))
                .thenAnswer(call -> { ((Runnable) call.getArgument(2)).run(); return true; });

        assertEquals(ConsumeConcurrentlyStatus.CONSUME_SUCCESS,
                consumer.consumeMessage(List.of(message(event("event-1", 4),
                        DiscoveryProductEventConsumer.EVENT_TYPE)), null));
        verify(writer).apply(snapshot(4));

        assertEquals(ConsumeConcurrentlyStatus.CONSUME_SUCCESS,
                consumer.consumeMessage(List.of(message(event("event-2", 5), "OtherEvent")), null));
        verify(inbox, never()).consume(eq(DiscoveryProductEventConsumer.CONSUMER),
                org.mockito.ArgumentMatchers.argThat(value -> "event-2".equals(value.eventId())), any());
    }

    @Test
    void invalidProducerOrVersionRequestsBrokerRetry() throws Exception {
        DomainEvent wrong = new DomainEvent("event-3", DiscoveryProductEventConsumer.EVENT_TYPE,
                "VoucherProduct", "41", 5, Instant.now(), "trace", "roamly-merchant",
                json.valueToTree(snapshot(4)));

        assertEquals(ConsumeConcurrentlyStatus.RECONSUME_LATER,
                consumer.consumeMessage(List.of(message(wrong,
                        DiscoveryProductEventConsumer.EVENT_TYPE)), null));
        verify(inbox, never()).consume(any(), any(), any());
    }

    @Test
    void acknowledgesReplayedEventWithoutUpdatingProjectionAgain() throws Exception {
        DomainEvent replayed = event("event-replayed", 6);
        when(inbox.consume(eq(DiscoveryProductEventConsumer.CONSUMER), eq(replayed), any()))
                .thenReturn(false);

        assertEquals(ConsumeConcurrentlyStatus.CONSUME_SUCCESS,
                consumer.consumeMessage(List.of(message(replayed,
                        DiscoveryProductEventConsumer.EVENT_TYPE)), null));
        verify(writer, never()).apply(any());
    }

    private DomainEvent event(String id, long version) {
        return new DomainEvent(id, DiscoveryProductEventConsumer.EVENT_TYPE, "VoucherProduct",
                "41", version, Instant.now(), "trace", "roamly-product",
                json.valueToTree(snapshot(version)));
    }

    private DiscoveryProductSnapshot snapshot(long version) {
        return new DiscoveryProductSnapshot(41, 10, "双人餐", "周末通用", "PACKAGE",
                500L, 800L, null, 12, 8, "APPROVED", "ON_SALE", null, null,
                version, LocalDateTime.of(2026, 11, 5, 12, 0).plusSeconds(version));
    }

    private MessageExt message(DomainEvent event, String tag) throws Exception {
        MessageExt value = new MessageExt();
        value.setTags(tag);
        value.setBody(json.writeValueAsBytes(event));
        return value;
    }
}
