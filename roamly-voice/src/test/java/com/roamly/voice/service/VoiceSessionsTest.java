package com.roamly.voice.service;

import static org.junit.jupiter.api.Assertions.*;
import static com.roamly.voice.service.agent.PolicyFixture.ACTIVE;
import static org.mockito.Mockito.*;

import com.roamly.voice.exception.BusinessException;

import com.roamly.voice.service.agent.AgentPolicy;
import com.roamly.voice.service.agent.PolicyFixture;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Duration;
import java.util.*;

/** 单次票据必须匹配发起会话的登录身份。 */
class VoiceSessionsTest {
    @Test
    @SuppressWarnings("unchecked")
    void reconnectRequiresSameOwnerAndFreshTicket() {
        var redis = mock(StringRedisTemplate.class);
        ValueOperations<String, String> values = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(values);
        var store = new HashMap<String, String>();
        when(values.increment(anyString())).thenReturn(1L);
        doAnswer(
                        i -> {
                            store.put(i.getArgument(0), i.getArgument(1));
                            return null;
                        })
                .when(values)
                .set(anyString(), anyString(), any(Duration.class));
        when(values.get(anyString())).thenAnswer(i -> store.get(i.getArgument(0, String.class)));
        when(values.getAndDelete(anyString()))
                .thenAnswer(i -> store.remove(i.getArgument(0, String.class)));
        var tools = mock(BusinessTools.class);
        var model = mock(IntentModel.class);
        when(model.available(any())).thenReturn(true);
        var sessions =
                new VoiceSessions(
                        redis,
                        tools,
                        model,
                        mock(com.roamly.voice.client.AgentMemoryClient.class),
                        mock(AssistantLease.class));
        var runtime = mock(VoiceRuntime.class);
        when(runtime.current()).thenReturn(ACTIVE);
        when(runtime.policy()).thenReturn(ACTIVE);
        ReflectionTestUtils.setField(sessions, "runtime", runtime);
        ReflectionTestUtils.setField(sessions, "enabled", true);
        ReflectionTestUtils.setField(sessions, "audio", true);

        when(tools.user()).thenReturn("1");
        var first =
                sessions.open(new VoiceSessions.Open(null, "330100", null, null, null, null, null));
        var reconnect =
                new VoiceSessions.Open(first.sessionId(), null, null, null, null, null, null);
        assertEquals(first.sessionId(), sessions.consume(first.ticket()));
        assertNull(sessions.consume(first.ticket()));
        var oldTicket = sessions.open(reconnect).ticket();
        when(runtime.current()).thenReturn(AgentPolicy.decode(PolicyFixture.snapshot(2)));
        assertNull(sessions.consume(oldTicket));
        when(runtime.current()).thenReturn(ACTIVE);
        assertNull(sessions.consume(oldTicket));
        var ticket = sessions.open(reconnect).ticket();
        when(tools.user()).thenReturn("2");
        assertNull(sessions.consume(ticket));
        assertThrows(BusinessException.class, () -> sessions.open(reconnect));
        when(tools.user()).thenReturn("1");
        assertNull(sessions.consume(ticket));
        assertEquals(first.sessionId(), sessions.consume(sessions.open(reconnect).ticket()));
    }
}
