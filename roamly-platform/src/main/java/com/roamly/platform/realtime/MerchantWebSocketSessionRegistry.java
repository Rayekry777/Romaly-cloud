package com.roamly.platform.realtime;

import com.roamly.platform.event.RealtimeRefreshEvent;

import java.io.IOException;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import tools.jackson.databind.json.JsonMapper;

/** 按门店保存本实例商户WebSocket，只投递资源刷新提示。 */
@Slf4j
@Component
public class MerchantWebSocketSessionRegistry {
    private final Map<String, Set<WebSocketSession>> sessionsByShop = new ConcurrentHashMap<>();
    private final JsonMapper json = JsonMapper.builder().build();

    void register(String shopId, WebSocketSession session) {
        sessionsByShop.computeIfAbsent(shopId, ignored -> ConcurrentHashMap.newKeySet()).add(session);
    }

    void unregister(String shopId, WebSocketSession session) {
        Set<WebSocketSession> sessions = sessionsByShop.get(shopId);
        if (sessions == null) return;
        sessions.remove(session);
        if (sessions.isEmpty()) sessionsByShop.remove(shopId, sessions);
    }

    /** shopId为空的管理事件不发送给商户；发送失败只清理本地连接。 */
    void broadcast(RealtimeRefreshEvent event) {
        if (event.shopId() == null) return;
        Set<WebSocketSession> sessions = sessionsByShop.get(event.shopId());
        if (sessions == null) return;
        TextMessage message = new TextMessage(json.writeValueAsString(event));
        sessions.removeIf(session -> !session.isOpen());
        for (WebSocketSession session : Set.copyOf(sessions)) {
            try {
                synchronized (session) {
                    session.sendMessage(message);
                }
            } catch (IOException | IllegalStateException exception) {
                sessions.remove(session);
                closeQuietly(session);
                log.debug("[商户实时事件] 移除已断开的WebSocket连接，shopId={}", event.shopId());
            }
        }
        if (sessions.isEmpty()) sessionsByShop.remove(event.shopId(), sessions);
    }

    int activeSessionCount(String shopId) {
        Set<WebSocketSession> sessions = sessionsByShop.get(shopId);
        return sessions == null ? 0 : sessions.size();
    }

    private void closeQuietly(WebSocketSession session) {
        try {
            session.close();
        } catch (IOException ignored) {
            // 已断开的连接无需重复处理。
        }
    }
}
