package com.roamly.platform.realtime;

import com.roamly.platform.event.RealtimeRefreshEvent;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import java.io.IOException;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

class AdminSseSessionRegistryTest {
    @Test
    void keepsConnectionUntilExplicitDisconnect() {
        AdminSseSessionRegistry registry = new AdminSseSessionRegistry();

        SseEmitter emitter = registry.register("7", List.of("REFUND_MANAGE"));

        assertEquals(0L, emitter.getTimeout());
        assertEquals(1, registry.activeSessionCount());
        assertDoesNotThrow(registry::heartbeat);
        registry.disconnectAdmin("7");
        assertEquals(0, registry.activeSessionCount());
    }

    @Test
    void broadcastsOnlyToMatchingPermission() throws Exception {
        SseEmitter allowed = mock(SseEmitter.class);
        SseEmitter denied = mock(SseEmitter.class);
        java.util.ArrayDeque<SseEmitter> emitters = new java.util.ArrayDeque<>(List.of(allowed, denied));
        AdminSseSessionRegistry registry = new AdminSseSessionRegistry(emitters::removeFirst);
        registry.register("7", List.of("REFUND_MANAGE"));
        registry.register("8", List.of("TRADE_READ"));

        registry.broadcast(RealtimeRefreshEvent.of("event-1", "REFUND_UPDATED", "91", "3",
            LocalDateTime.of(2026, 10, 15, 12, 0)));

        verify(allowed).send(any(SseEmitter.SseEventBuilder.class));
        verify(denied, never()).send(any(SseEmitter.SseEventBuilder.class));
        assertEquals(2, registry.activeSessionCount());
    }

    @Test
    void removesConnectionWhenBroadcastFails() throws Exception {
        SseEmitter emitter = mock(SseEmitter.class);
        doThrow(new IOException("closed")).when(emitter).send(any(SseEmitter.SseEventBuilder.class));
        AdminSseSessionRegistry registry = new AdminSseSessionRegistry(() -> emitter);
        registry.register("7", List.of("TRADE_READ"));

        registry.broadcast(RealtimeRefreshEvent.of("event-2", "PAYMENT_UPDATED", "92", "4",
            LocalDateTime.of(2026, 10, 15, 12, 1)));

        assertEquals(0, registry.activeSessionCount());
    }
}
