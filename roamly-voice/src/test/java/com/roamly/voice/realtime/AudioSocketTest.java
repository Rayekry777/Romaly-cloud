package com.roamly.voice.realtime;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.roamly.voice.config.VoiceSocketConfig;
import com.roamly.voice.service.VoiceSessions;
import com.roamly.voice.service.agent.AgentPolicy;
import com.roamly.voice.service.agent.PolicyFixture;
import java.util.HashMap;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.web.socket.*;

/** 握手及连接就绪之间的策略切换不得让旧票越过新的授权边界。 */
class AudioSocketTest {
    @Test
    void rejectsEpochChangeDuringHandshakeOrBeforeReady() throws Exception {
        var sessions = mock(VoiceSessions.class);
        var handler = new AudioSocket(sessions);
        var config = new VoiceSocketConfig(handler, sessions);
        var request = mock(ServerHttpRequest.class);
        var response = mock(ServerHttpResponse.class);
        var headers = new HttpHeaders();
        headers.add("X-Voice-Ticket", "one-use");
        when(request.getHeaders()).thenReturn(headers);
        when(sessions.consume("one-use")).thenReturn("owned");
        var attrs = new HashMap<String, Object>();
        var first = PolicyFixture.ACTIVE;
        var next = AgentPolicy.decode(PolicyFixture.snapshot(2));
        when(sessions.audioPolicy()).thenReturn(first, next);
        assertFalse(config.beforeHandshake(request, response, handler, attrs));
        verify(response).setStatusCode(HttpStatus.UNAUTHORIZED);
        assertTrue(attrs.isEmpty());

        headers.set("X-Voice-Ticket", "second");
        when(sessions.consume("second")).thenReturn("owned");
        when(sessions.audioPolicy()).thenReturn(first, first, next);
        assertTrue(config.beforeHandshake(request, response, handler, attrs));
        var socket = mock(WebSocketSession.class);
        when(socket.getAttributes()).thenReturn(attrs);
        handler.afterConnectionEstablished(socket);
        verify(socket).close(CloseStatus.POLICY_VIOLATION);
        verify(socket, never()).sendMessage(any());
    }
}
