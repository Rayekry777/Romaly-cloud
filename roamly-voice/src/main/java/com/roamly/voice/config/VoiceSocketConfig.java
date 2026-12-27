package com.roamly.voice.config;

import com.roamly.voice.realtime.AudioSocket;
import com.roamly.voice.service.VoiceSessions;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.*;
import org.springframework.web.socket.*;
import org.springframework.web.socket.config.annotation.*;
import org.springframework.web.socket.server.HandshakeInterceptor;

import java.util.Map;

/** 消费者单次票据握手，与商家事件通道隔离。 */
@Configuration
@EnableWebSocket
@lombok.RequiredArgsConstructor
public class VoiceSocketConfig implements WebSocketConfigurer, HandshakeInterceptor {
    private final AudioSocket socket;
    private final VoiceSessions sessions;

    @Value("${voice.origin:https://servicewechat.com}")
    private String origin;

    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        registry.addHandler(socket, "/v1/voice/ws").addInterceptors(this).setAllowedOrigins(origin);
    }

    @Override
    public boolean beforeHandshake(
            ServerHttpRequest req,
            ServerHttpResponse res,
            WebSocketHandler handler,
            Map<String, Object> attrs) {
        var policy = sessions.audioPolicy().stamp();
        String sid = sessions.consume(req.getHeaders().getFirst("X-Voice-Ticket"));
        if (sid == null || !policy.equals(sessions.audioPolicy().stamp())) {
            res.setStatusCode(HttpStatus.UNAUTHORIZED);
            return false;
        }
        attrs.put("voice.sid", sid);
        attrs.put("voice.policy", policy);
        return true;
    }

    @Override
    public void afterHandshake(
            ServerHttpRequest req, ServerHttpResponse res, WebSocketHandler handler, Exception e) {}
}
