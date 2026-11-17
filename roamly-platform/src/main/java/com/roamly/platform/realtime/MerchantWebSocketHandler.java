package com.roamly.platform.realtime;

import com.roamly.platform.security.MerchantWebSocketHandshakeInterceptor;

import java.io.IOException;
import java.time.LocalDateTime;
import java.util.Map;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 保持单体CONNECTED与PING/PONG协议；任何入站消息都不修改业务状态。 */
public final class MerchantWebSocketHandler extends TextWebSocketHandler {
    private final MerchantWebSocketSessionRegistry sessions;
    private final JsonMapper json = JsonMapper.builder().build();

    /** 创建维护本实例商户连接的WebSocket处理器。 */
    public MerchantWebSocketHandler(MerchantWebSocketSessionRegistry sessions) {
        this.sessions = sessions;
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession session) throws Exception {
        String shopId = shopId(session);
        sessions.register(shopId, session);
        session.sendMessage(new TextMessage(json.writeValueAsString(Map.of(
            "type", "CONNECTED", "shopId", shopId, "occurredAt", LocalDateTime.now().toString()))));
    }

    @Override
    protected void handleTextMessage(WebSocketSession session, TextMessage message) throws Exception {
        JsonNode body;
        try {
            body = json.readTree(message.getPayload());
        } catch (RuntimeException exception) {
            session.sendMessage(new TextMessage("{\"type\":\"MESSAGE_INVALID\"}"));
            return;
        }
        if ("PING".equals(body.path("type").asText())) {
            session.sendMessage(new TextMessage(json.writeValueAsString(Map.of(
                "type", "PONG", "occurredAt", LocalDateTime.now().toString()))));
        }
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        Object shopId = session.getAttributes().get(MerchantWebSocketHandshakeInterceptor.SHOP_ID);
        if (shopId instanceof String id) sessions.unregister(id, session);
    }

    private String shopId(WebSocketSession session) throws IOException {
        Object value = session.getAttributes().get(MerchantWebSocketHandshakeInterceptor.SHOP_ID);
        if (value instanceof String id && id.matches("[1-9][0-9]{0,18}")) return id;
        session.close(CloseStatus.NOT_ACCEPTABLE.withReason("商户门店无效"));
        throw new IOException("商户门店无效");
    }
}
