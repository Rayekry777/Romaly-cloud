package com.roamly.platform.realtime;

import com.roamly.platform.event.RealtimeRefreshEvent;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.redis.connection.DefaultMessage;
import org.springframework.data.redis.core.StringRedisTemplate;

class RealtimeRefreshFanoutTest {
    private static final String SECRET = "test-secret-with-at-least-thirty-two-characters";

    @Test
    void signedRefreshIsBroadcastOnlyOncePerLiveInstance() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        when(redis.convertAndSend(anyString(), anyString())).thenReturn(2L);
        AdminSseSessionRegistry sessions = mock(AdminSseSessionRegistry.class);
        MerchantWebSocketSessionRegistry merchantSessions = mock(MerchantWebSocketSessionRegistry.class);
        RealtimeRefreshFanout fanout = new RealtimeRefreshFanout(redis, sessions, merchantSessions, SECRET);
        RealtimeRefreshEvent refresh = RealtimeRefreshEvent.of("event-1", "MERCHANT_REVIEWED",
            "91", "7", LocalDateTime.of(2026, 10, 15, 12, 0));

        fanout.publish(refresh);
        ArgumentCaptor<String> payload = ArgumentCaptor.forClass(String.class);
        verify(redis).convertAndSend(anyString(), payload.capture());
        DefaultMessage message = new DefaultMessage(new byte[0],
            payload.getValue().getBytes(StandardCharsets.UTF_8));
        fanout.onMessage(message, null);
        fanout.onMessage(message, null);

        verify(sessions, times(1)).broadcast(refresh);
        verify(merchantSessions, times(1)).broadcast(refresh);
    }

    @Test
    void noLiveSubscriberFailsSoRocketMqCanRetry() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        when(redis.convertAndSend(anyString(), anyString())).thenReturn(0L);
        RealtimeRefreshFanout fanout = new RealtimeRefreshFanout(redis,
            mock(AdminSseSessionRegistry.class), mock(MerchantWebSocketSessionRegistry.class), SECRET);

        assertThrows(IllegalStateException.class, () -> fanout.publish(
            RealtimeRefreshEvent.of("event-2", "PAYMENT_UPDATED", "92", null,
                LocalDateTime.of(2026, 10, 15, 12, 1))));
    }

    @Test
    void forgedPayloadIsRejectedWithoutBroadcast() {
        AdminSseSessionRegistry sessions = mock(AdminSseSessionRegistry.class);
        RealtimeRefreshFanout fanout = new RealtimeRefreshFanout(
            mock(StringRedisTemplate.class), sessions, mock(MerchantWebSocketSessionRegistry.class), SECRET);
        String forged = "{\"eventId\":\"event-3\",\"type\":\"PAYMENT_UPDATED\","
            + "\"resourceId\":\"93\",\"shopId\":null,\"occurredAt\":\"2026-10-15T12:02:00\","
            + "\"signature\":\"forged\"}";

        fanout.onMessage(new DefaultMessage(new byte[0], forged.getBytes(StandardCharsets.UTF_8)), null);

        verify(sessions, never()).broadcast(any());
    }
}
