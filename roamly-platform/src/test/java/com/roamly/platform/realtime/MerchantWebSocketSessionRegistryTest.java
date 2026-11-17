package com.roamly.platform.realtime;

import com.roamly.platform.event.RealtimeRefreshEvent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.time.LocalDateTime;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

class MerchantWebSocketSessionRegistryTest {
    @Test
    void broadcastsExactRefreshOnlyToMatchingShop() throws Exception {
        WebSocketSession matching = openSession();
        WebSocketSession other = openSession();
        MerchantWebSocketSessionRegistry registry = new MerchantWebSocketSessionRegistry();
        registry.register("9007199254740993", matching);
        registry.register("2", other);

        registry.broadcast(RealtimeRefreshEvent.of("event-1", "VOUCHER_REDEEMED", "91",
            "9007199254740993", LocalDateTime.of(2026, 10, 15, 12, 0)));

        ArgumentCaptor<TextMessage> message = ArgumentCaptor.forClass(TextMessage.class);
        verify(matching).sendMessage(message.capture());
        verify(other, never()).sendMessage(any());
        String payload = message.getValue().getPayload();
        assertTrueField(payload, "\"eventId\":\"event-1\"");
        assertTrueField(payload, "\"shopId\":\"9007199254740993\"");
        assertTrueField(payload, "\"requiredPermission\":\"admin:trade:read\"");
    }

    @Test
    void removesBrokenSessionWithoutAffectingBusinessFlow() throws Exception {
        WebSocketSession broken = openSession();
        doThrow(new IOException("closed")).when(broken).sendMessage(any());
        MerchantWebSocketSessionRegistry registry = new MerchantWebSocketSessionRegistry();
        registry.register("7", broken);

        registry.broadcast(RealtimeRefreshEvent.of("event-2", "PAYMENT_UPDATED", "92", "7",
            LocalDateTime.of(2026, 10, 15, 12, 1)));

        assertEquals(0, registry.activeSessionCount("7"));
        verify(broken).close();
    }

    private WebSocketSession openSession() {
        WebSocketSession session = mock(WebSocketSession.class);
        when(session.isOpen()).thenReturn(true);
        return session;
    }

    private void assertTrueField(String payload, String field) {
        org.junit.jupiter.api.Assertions.assertTrue(payload.contains(field), payload);
    }
}
