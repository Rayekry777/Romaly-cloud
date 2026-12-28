package com.roamly.voice.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.roamly.voice.service.AssistantLease;
import com.google.gson.JsonParser;
import com.roamly.voice.service.agent.*;
import com.roamly.voice.service.agent.AgentPort.Message;
import java.net.http.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.util.ReflectionTestUtils;

/** 所有 HTTP 边界均由测试替身截获，不会使用任何真实模型或额度。 */
class TextQuotaTest {
    private final TextQuota quota = spy(new TextQuota(AgentPolicy.MODEL, "2099-01-01T00:00:00Z"));
    private final AssistantLease lease = mock(AssistantLease.class);
    private final IntentModel model = spy(new IntentModel(mock(StringRedisTemplate.class)));
    private VoiceRuntime runtime;

    @BeforeEach
    void setup() throws Exception {
        var source = mock(VoiceRuntimeSource.class);
        when(source.current()).thenReturn(PolicyFixture.snapshot(5));
        runtime = VoiceRuntimeTest.runtime(source, lease, model);
        ReflectionTestUtils.setField(model, "runtime", runtime);
        ReflectionTestUtils.setField(model, "enabled", true);
        ReflectionTestUtils.setField(model, "quota", quota);
        ReflectionTestUtils.setField(model, "modelKey", "test");
        ReflectionTestUtils.setField(model, "endpoint",
                "https://test.cn-beijing.maas.aliyuncs.com/compatible-mode/v1/chat/completions");
        doThrow(new AssertionError("unexpected transport")).when(model).exchange(any());
        runtime.poll();
    }

    @AfterEach
    void close() { runtime.stop(); }

    private void response(int status, String body) throws Exception {
        @SuppressWarnings("unchecked") HttpResponse<String> reply = mock(HttpResponse.class);
        when(reply.statusCode()).thenReturn(status);
        when(reply.body()).thenReturn(body);
        doReturn(reply).when(model).exchange(any());
    }

    @Test
    void beijingCompatibilityEndpointsRequireAnExplicitExactUrl() throws Exception {
        var path = "/compatible-mode/v1/chat/completions";
        for (String host : List.of("dashscope.aliyuncs.com", "trial.cn-beijing.maas.aliyuncs.com")) {
            String url = "https://" + host + path;
            ReflectionTestUtils.setField(model, "endpoint", url);
            assertTrue(model.probe(5, "PLUS", false).ok());
            assertTrue(model.probe(5, "FLASH", false).ok());
            for (String invalid : List.of(url + "?x=1", url + "#section", url + "/", url + " ",
                    "https://" + host + ":443" + path, "https://user@" + host + path,
                    "https://" + host + ".example.org" + path, "http://" + host + path,
                    "https://" + host.toUpperCase(Locale.ROOT) + path,
                    "https://dashscope-intl.aliyuncs.com" + path)) {
                ReflectionTestUtils.setField(model, "endpoint", invalid);
                assertFalse(model.available(IntentModel.Feature.PLUS), invalid);
                assertFalse(model.available(IntentModel.Feature.FLASH), invalid);
            }
        }
        verify(model, never()).exchange(any());
    }

    @Test
    void compatibilityEndpointNeverRetriesOnAnotherHost() throws Exception {
        String endpoint = "https://dashscope.aliyuncs.com/compatible-mode/v1/chat/completions";
        ReflectionTestUtils.setField(model, "endpoint", endpoint);
        response(403, "{}");
        assertFalse(model.probe(5, "FLASH", true).ok());
        assertFalse(model.probe(5, "PLUS", true).ok());
        verify(model).exchange(argThat(request -> request.uri().toString().equals(endpoint)));
        verify(model, times(1)).exchange(any());
    }

    @Test
    void retriesUntilAcknowledgedAndDoesNotUseLegacyDailyLimit() {
        assertTrue(quota.mayRenew(new AgentPolicy.Quota(1, 100000)));
        assertFalse(quota.mayRenew(new AgentPolicy.Quota(0, 0)));
        quota.record("id", "PLUS", 5, 42, 10, -1, "CANCELLED");
        assertEquals(quota.usage().get("events"), quota.usage().get("events"));
        quota.acknowledge(1);
        assertEquals(0, quota.usage().get("pending"));
    }

    @Test
    void disabledDeploymentDoesNotSendEvenWithAValidPolicy() throws Exception {
        ReflectionTestUtils.setField(model, "enabled", false);
        assertFalse(model.available(IntentModel.Feature.PLUS));
        assertFalse(model.mayRenew());
        assertEquals("DISABLED", model.probe(5, "PLUS", true).code());
        verify(model, never()).exchange(any());
    }

    @Test
    void unverifiedAndZeroDailyCapDenyWithoutATransport() throws Exception {
        assertFalse(new TextQuota("qwen-plus", "2099-01-01T00:00:00Z").verified());
        assertFalse(new TextQuota(AgentPolicy.MODEL, "2000-01-01T00:00:00Z").verified());
        assertTrue(model.probe(5, "PLUS", false).ok());
        assertFalse(model.probe(4, "PLUS", true).ok());
        verify(model, never()).exchange(any());
    }

    @Test
    void eachInvocationUsesTheSameModelPoolAndOnlySettlesReportedUsage() throws Exception {
        response(200, """
                {"choices":[{"finish_reason":"stop","message":{"content":"正常"}}],"usage":{"total_tokens":21}}
                """);
        assertTrue(model.probe(5, "FLASH", true).ok());
        response(200, """
                {"choices":[{"finish_reason":"stop","message":{"content":"正常"}}]}
                """);
        var result = model.probe(5, "PLUS", true);
        assertTrue(result.ok());
        assertEquals(-1, result.totalTokens());
        verify(quota).record(anyString(), eq("FLASH"), eq(5L), anyLong(), anyLong(), eq(21L), eq("OK"));
        verify(quota).record(anyString(), eq("PLUS"), eq(5L), anyLong(), anyLong(), eq(-1L), eq("OK"));
        assertEquals(1.0, runtime.metrics.get("roamly.voice.model.status").gauge().value());
    }

    @Test
    void quotaExhaustionAndRateLimitDoNotRetryWithOtherRole() throws Exception {
        response(403, "{}");
        assertEquals("ALLOCATION_DENIED", model.probe(5, "PLUS", true).code());
        assertFalse(model.probe(5, "FLASH", true).ok());
        verify(model, times(1)).exchange(any());
        assertEquals(0.0, runtime.metrics.get("roamly.voice.model.status").gauge().value());
    }

    @Test
    void temporaryRateLimitClosesBothRoles() throws Exception {
        response(429, "{}");
        assertEquals("RATE_LIMITED", model.probe(5, "PLUS", true).code());
        assertFalse(model.available(IntentModel.Feature.FLASH));
    }

    @Test
    void timeoutsRecordUnknownUsage() throws Exception {
        doThrow(new HttpTimeoutException("offline")).when(model).exchange(any());
        assertFalse(model.probe(5, "PLUS", true).ok());
        verify(quota).record(anyString(), eq("PLUS"), eq(5L), anyLong(), anyLong(), eq(-1L), eq("FAILED"));
    }

    @Test
    void truncatedOutputAndToolsInLightRoleAreRejected() throws Exception {
        assertThrows(IllegalStateException.class, () -> model.complete(true, List.of(Message.text("user","你好")),
                Set.of("previewPurchase"), Long.MAX_VALUE));
        verify(model, never()).exchange(any());
        response(200, """
                {"choices":[{"finish_reason":"length","message":{"content":"未完"}}]}
                """);
        assertFalse(model.probe(5, "PLUS", true).ok());
        assertTrue(model.available(IntentModel.Feature.FLASH));
    }
}
