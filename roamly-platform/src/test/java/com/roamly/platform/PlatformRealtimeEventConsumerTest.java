package com.roamly.platform;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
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
import org.mockito.ArgumentCaptor;
import tools.jackson.databind.json.JsonMapper;

class PlatformRealtimeEventConsumerTest {
    private final JsonMapper json = JsonMapper.builder().build();

    @Test
    void validEventIsDeduplicatedAndBroadcastWithMonolithShape() throws Exception {
        JdbcInbox inbox = mock(JdbcInbox.class);
        AdminSseSessionRegistry sessions = mock(AdminSseSessionRegistry.class);
        doAnswer(invocation -> {
            invocation.getArgument(2, Runnable.class).run();
            return true;
        }).when(inbox).consume(eq("roamly-platform-realtime"), any(), any());
        PlatformRealtimeEventConsumer consumer = new PlatformRealtimeEventConsumer(inbox, sessions,
            mock(PlatformRealtimeDeadLetterPublisher.class));
        DomainEvent event = event("event-1", "REFUND_UPDATED", "roamly-finance", "99", "7");

        assertEquals(ConsumeConcurrentlyStatus.CONSUME_SUCCESS,
            consumer.consumeMessage(List.of(message(event)), null));

        ArgumentCaptor<RealtimeRefreshEvent> refresh = ArgumentCaptor.forClass(RealtimeRefreshEvent.class);
        verify(sessions).broadcast(refresh.capture());
        assertEquals("event-1", refresh.getValue().eventId());
        assertEquals("REFUND_UPDATED", refresh.getValue().type());
        assertEquals("99", refresh.getValue().resourceId());
        assertEquals("7", refresh.getValue().shopId());
        assertEquals("admin:refund:manage", refresh.getValue().requiredPermission());
    }

    @Test
    void mismatchedProducerIsRetriedWithoutInboxEffect() throws Exception {
        JdbcInbox inbox = mock(JdbcInbox.class);
        PlatformRealtimeEventConsumer consumer = new PlatformRealtimeEventConsumer(inbox,
            mock(AdminSseSessionRegistry.class), mock(PlatformRealtimeDeadLetterPublisher.class));

        assertEquals(ConsumeConcurrentlyStatus.RECONSUME_LATER, consumer.consumeMessage(
            List.of(message(event("event-2", "REFUND_UPDATED", "roamly-trade", "99", null))), null));
        verify(inbox, never()).consume(any(), any(), any());
    }

    @Test
    void exhaustedInvalidEventIsDeadLettered() throws Exception {
        PlatformRealtimeDeadLetterPublisher deadLetters = mock(PlatformRealtimeDeadLetterPublisher.class);
        PlatformRealtimeEventConsumer consumer = new PlatformRealtimeEventConsumer(mock(JdbcInbox.class),
            mock(AdminSseSessionRegistry.class), deadLetters);
        MessageExt message = message(event("event-3", "REFUND_UPDATED", "roamly-trade", "99", null));
        message.setReconsumeTimes(PlatformRealtimeEventConsumer.MAX_RECONSUME_TIMES);

        assertEquals(ConsumeConcurrentlyStatus.CONSUME_SUCCESS,
            consumer.consumeMessage(List.of(message), null));
        verify(deadLetters).publish(eq(message), any(Exception.class));
    }

    private DomainEvent event(String id, String type, String producer, String aggregateId, String shopId) {
        var payload = json.createObjectNode();
        if (shopId != null) payload.put("shopId", shopId);
        return new DomainEvent(id, type, "REALTIME_REFRESH", aggregateId, 1,
            Instant.parse("2026-10-15T04:00:00Z"), "trace-" + id, producer, payload);
    }

    private MessageExt message(DomainEvent event) throws Exception {
        MessageExt message = new MessageExt();
        message.setTopic("roamly-realtime-event");
        message.setTags(event.eventType());
        message.setKeys(event.eventId());
        message.setBody(json.writeValueAsString(event).getBytes(StandardCharsets.UTF_8));
        return message;
    }
}
