package com.roamly.platform.realtime;

import com.roamly.platform.security.MerchantWebSocketHandshakeInterceptor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

class MerchantWebSocketHandlerTest {
    @Test
    void preservesConnectedPingPongAndInvalidMessageProtocol() throws Exception {
        MerchantWebSocketSessionRegistry registry = new MerchantWebSocketSessionRegistry();
        MerchantWebSocketHandler handler = new MerchantWebSocketHandler(registry);
        WebSocketSession session = mock(WebSocketSession.class);
        Map<String, Object> attributes = new HashMap<>();
        attributes.put(MerchantWebSocketHandshakeInterceptor.SHOP_ID, "9007199254740993");
        when(session.getAttributes()).thenReturn(attributes);

        handler.afterConnectionEstablished(session);
        handler.handleTextMessage(session, new TextMessage("{\"type\":\"PING\"}"));
        handler.handleTextMessage(session, new TextMessage("not-json"));

        ArgumentCaptor<TextMessage> messages = ArgumentCaptor.forClass(TextMessage.class);
        verify(session, org.mockito.Mockito.times(3)).sendMessage(messages.capture());
        assertTrue(messages.getAllValues().get(0).getPayload().contains("\"type\":\"CONNECTED\""));
        assertTrue(messages.getAllValues().get(0).getPayload().contains("\"shopId\":\"9007199254740993\""));
        assertTrue(messages.getAllValues().get(1).getPayload().contains("\"type\":\"PONG\""));
        assertEquals("{\"type\":\"MESSAGE_INVALID\"}", messages.getAllValues().get(2).getPayload());
        assertEquals(1, registry.activeSessionCount("9007199254740993"));

        handler.afterConnectionClosed(session, CloseStatus.NORMAL);
        assertEquals(0, registry.activeSessionCount("9007199254740993"));
    }
}
