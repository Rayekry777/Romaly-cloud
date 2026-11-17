package com.roamly.platform.realtime;

import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.DefaultMessage;
import org.springframework.data.redis.core.StringRedisTemplate;

class AdminSessionInvalidationFanoutTest {
    private static final String SECRET = "test-secret-with-at-least-thirty-two-characters";

    @Test
    void publishesMinimalMessageAndDisconnectsTheLocalInstance() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        when(redis.convertAndSend(anyString(), anyString())).thenReturn(2L);
        AdminSseSessionRegistry sessions = mock(AdminSseSessionRegistry.class);
        AdminSessionInvalidationFanout fanout = new AdminSessionInvalidationFanout(redis, sessions, SECRET);

        fanout.publish("event-1", "7", "ROLE_CHANGED");
        var payload = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(redis).convertAndSend(anyString(), payload.capture());
        fanout.onMessage(new DefaultMessage(new byte[0], payload.getValue().getBytes(StandardCharsets.UTF_8)), null);

        verify(sessions).disconnectAdmin("7");
    }

    @Test
    void noLiveSubscriberFailsSoRocketMqCanRetry() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        when(redis.convertAndSend(anyString(), anyString())).thenReturn(0L);
        AdminSessionInvalidationFanout fanout = new AdminSessionInvalidationFanout(redis,
            mock(AdminSseSessionRegistry.class), SECRET);

        assertThrows(IllegalStateException.class,
            () -> fanout.publish("event-2", "8", "ACCOUNT_DISABLED"));
    }

    @Test
    void rejectsInvalidInternalPayloadWithoutDisconnecting() {
        AdminSseSessionRegistry sessions = mock(AdminSseSessionRegistry.class);
        AdminSessionInvalidationFanout fanout = new AdminSessionInvalidationFanout(
            mock(StringRedisTemplate.class), sessions, SECRET);

        fanout.onMessage(new DefaultMessage(new byte[0],
            "{\"eventId\":\"event-3\",\"adminId\":\"7\",\"reason\":\"LOGOUT\",\"signature\":\"forged\"}"
                .getBytes(StandardCharsets.UTF_8)), null);

        verify(sessions, never()).disconnectAdmin(anyString());
    }
}
