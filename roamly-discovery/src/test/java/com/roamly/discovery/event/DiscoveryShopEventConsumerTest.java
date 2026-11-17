package com.roamly.discovery.event;

import com.roamly.discovery.service.DiscoveryShopProjectionWriter;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.doThrow;

import com.roamly.api.discovery.DiscoveryShopSnapshot;
import com.roamly.api.event.DomainEvent;
import com.roamly.infrastructure.event.JdbcInbox;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import org.apache.rocketmq.client.consumer.listener.ConsumeConcurrentlyStatus;
import org.apache.rocketmq.common.message.MessageExt;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class DiscoveryShopEventConsumerTest {
    private final JsonMapper json = JsonMapper.builder().build();
    private final JdbcInbox inbox = mock(JdbcInbox.class);
    private final DiscoveryShopProjectionWriter writer = mock(DiscoveryShopProjectionWriter.class);
    private final DiscoveryDeadLetterPublisher deadLetters = mock(DiscoveryDeadLetterPublisher.class);
    private final DiscoveryShopEventConsumer consumer =
            new DiscoveryShopEventConsumer(inbox, writer, deadLetters);

    @Test
    void commitsSnapshotThroughDedicatedInboxAndIgnoresOtherTags() throws Exception {
        when(inbox.consume(eq(DiscoveryShopEventConsumer.CONSUMER), any(), any()))
                .thenAnswer(call -> { ((Runnable) call.getArgument(2)).run(); return true; });

        assertEquals(ConsumeConcurrentlyStatus.CONSUME_SUCCESS,
                consumer.consumeMessage(List.of(message(event("event-1", 4),
                        DiscoveryShopEventConsumer.EVENT_TYPE)), null));
        verify(writer).apply(snapshot(4));

        assertEquals(ConsumeConcurrentlyStatus.CONSUME_SUCCESS,
                consumer.consumeMessage(List.of(message(event("event-2", 5), "ShopReviewChanged")), null));
        verify(inbox, never()).consume(eq(DiscoveryShopEventConsumer.CONSUMER),
                org.mockito.ArgumentMatchers.argThat(value -> "event-2".equals(value.eventId())), any());
    }

    @Test
    void invalidProducerOrVersionRequestsRetry() throws Exception {
        DomainEvent wrong = new DomainEvent("event-3", DiscoveryShopEventConsumer.EVENT_TYPE,
                "Shop", "30", 5, Instant.now(), "trace", "roamly-product",
                json.valueToTree(snapshot(4)));

        assertEquals(ConsumeConcurrentlyStatus.RECONSUME_LATER,
                consumer.consumeMessage(List.of(message(wrong,
                        DiscoveryShopEventConsumer.EVENT_TYPE)), null));
        verify(inbox, never()).consume(any(), any(), any());
    }

    @Test
    void duplicateEventAcknowledgesWithoutSecondProjectionEffect() throws Exception {
        DomainEvent replay = event("event-replay", 6);
        when(inbox.consume(eq(DiscoveryShopEventConsumer.CONSUMER), eq(replay), any())).thenReturn(false);

        assertEquals(ConsumeConcurrentlyStatus.CONSUME_SUCCESS,
                consumer.consumeMessage(List.of(message(replay,
                        DiscoveryShopEventConsumer.EVENT_TYPE)), null));
        verify(writer, never()).apply(any());
    }

    @Test
    void exhaustedFailureAcknowledgesOnlyAfterDeadLetterConfirmation() throws Exception {
        MessageExt exhausted = message(new DomainEvent("event-dead",
                DiscoveryShopEventConsumer.EVENT_TYPE, "Shop", "30", 5, Instant.now(),
                "trace", "roamly-product", json.valueToTree(snapshot(4))),
                DiscoveryShopEventConsumer.EVENT_TYPE);
        exhausted.setKeys("event-dead");
        exhausted.setReconsumeTimes(DiscoveryShopEventConsumer.MAX_RECONSUME_TIMES);

        assertEquals(ConsumeConcurrentlyStatus.CONSUME_SUCCESS,
                consumer.consumeMessage(List.of(exhausted), null));
        verify(deadLetters).publish(eq(exhausted), eq(DiscoveryShopEventConsumer.CONSUMER), any());
    }

    @Test
    void failedDeadLetterPublishKeepsOriginalMessageRetrying() throws Exception {
        MessageExt exhausted = message(new DomainEvent("event-dead-failed",
                DiscoveryShopEventConsumer.EVENT_TYPE, "Shop", "30", 5, Instant.now(),
                "trace", "roamly-product", json.valueToTree(snapshot(4))),
                DiscoveryShopEventConsumer.EVENT_TYPE);
        exhausted.setKeys("event-dead-failed");
        exhausted.setReconsumeTimes(DiscoveryShopEventConsumer.MAX_RECONSUME_TIMES);
        doThrow(new IllegalStateException("broker unavailable")).when(deadLetters)
                .publish(eq(exhausted), eq(DiscoveryShopEventConsumer.CONSUMER), any());

        assertEquals(ConsumeConcurrentlyStatus.RECONSUME_LATER,
                consumer.consumeMessage(List.of(exhausted), null));
    }

    private DomainEvent event(String id, long version) {
        return new DomainEvent(id, DiscoveryShopEventConsumer.EVENT_TYPE, "Shop", "30", version,
                Instant.now(), "trace", "roamly-merchant", json.valueToTree(snapshot(version)));
    }

    private DiscoveryShopSnapshot snapshot(long version) {
        return new DiscoveryShopSnapshot(30, "门店", 106, 1, "美食", "火锅", "330100",
                "330106", "", "西湖", "地址", 120.1, 30.1, 80L, 12, 3, 47,
                "09:00-18:00", "ACTIVE", version,
                LocalDateTime.of(2026, 11, 5, 12, 0).plusSeconds(version));
    }

    private MessageExt message(DomainEvent event, String tag) throws Exception {
        MessageExt value = new MessageExt();
        value.setTags(tag);
        value.setBody(json.writeValueAsBytes(event));
        return value;
    }
}
