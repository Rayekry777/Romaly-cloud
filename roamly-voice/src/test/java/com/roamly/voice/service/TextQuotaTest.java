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
    private final TextQuota quota = spy(new TextQuota("http://localhost:9999", "test",
            AgentPolicy.MODEL, "2099-01-01T00:00:00Z"));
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
        doReturn(false).when(quota).mayRenew(any());
        doThrow(new AssertionError("unexpected transport")).when(model).exchange(any());
        doReturn(JsonParser.parseString("{\"allowed\":true,\"remainingCalls\":19,\"remainingUnits\":5000}").getAsJsonObject())
                .when(quota).post(anyString(), anyMap(), anyLong());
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
        verify(quota, never()).post(anyString(), anyMap(), anyLong());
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
        verify(quota, times(1)).post(eq("reservations"), anyMap(), anyLong());
    }

    @Test
    void unlimitedNeverBypassesSharedCallLimitTokenFloorOrVerification() {
        var value = JsonParser.parseString("""
                {"verified":true,"validUntil":"2099-01-01T00:00:00Z","usedCalls":24,"remainingCalls":-1,"remainingUnits":1001}
                """).getAsJsonObject();
        var unlimited = new AgentPolicy.Quota(-1,1000);
        assertTrue(TextQuota.permitsRenewal(unlimited,value));
        assertTrue(TextQuota.permitsRenewal(new AgentPolicy.Quota(25,1000),value));
        assertFalse(TextQuota.permitsRenewal(new AgentPolicy.Quota(24,1000),value));
        assertFalse(TextQuota.permitsRenewal(new AgentPolicy.Quota(0,1000),value));
        assertFalse(TextQuota.permitsRenewal(new AgentPolicy.Quota(-2,1000),value));
        for (String field : List.of("remainingCalls","remainingUnits","usedCalls","verified","validUntil")) {
            var invalid = value.deepCopy();
            invalid.remove(field);
            assertFalse(TextQuota.permitsRenewal(unlimited,invalid));
            invalid.add(field,com.google.gson.JsonNull.INSTANCE);
            assertFalse(TextQuota.permitsRenewal(unlimited,invalid));
        }
        for (String invalid : List.of("0","-2","-1.5","\"-1\"","true")) {
            value.add("remainingCalls",JsonParser.parseString(invalid));
            assertFalse(TextQuota.permitsRenewal(unlimited,value));
        }
        value.addProperty("remainingCalls",1);
        assertTrue(TextQuota.permitsRenewal(unlimited,value));
        value.addProperty("remainingUnits",1000);
        assertFalse(TextQuota.permitsRenewal(unlimited,value));
        value.addProperty("remainingUnits",5000);
        value.addProperty("verified",false);
        assertFalse(TextQuota.permitsRenewal(unlimited,value));
    }

    @Test
    void unlimitedStillReservesBothRolesAndRejectsMissingQuotaMetrics() throws Exception {
        var unlimited = new AgentPolicy.Quota(-1,1000);
        doReturn(JsonParser.parseString("{\"allowed\":true,\"remainingCalls\":-1,\"remainingUnits\":1000}").getAsJsonObject())
                .when(quota).post(eq("reservations"),anyMap(),anyLong());
        for (String role : List.of("PLUS","FLASH")) quota.reserve(role,unlimited,role,100,Long.MAX_VALUE);
        verify(quota,times(2)).post(eq("reservations"),argThat(req -> req.get("dailyLimit").equals(-1)
                && req.get("reserveTokens").equals(1000)),anyLong());
        assertEquals(-1L,quota.usage().get("remainingCalls"));
        for (String body : List.of("{\"allowed\":true}", "{\"allowed\":true,\"remainingCalls\":null,\"remainingUnits\":1000}",
                "{\"allowed\":true,\"remainingCalls\":-1,\"remainingUnits\":999}")) {
            doReturn(JsonParser.parseString(body).getAsJsonObject())
                    .when(quota).post(eq("reservations"),anyMap(),anyLong());
            assertThrows(IllegalStateException.class,() -> quota.reserve("bad",unlimited,"PLUS",100,Long.MAX_VALUE));
        }
        assertNull(quota.usage().get("remainingCalls"));
    }

    @Test
    void permitExhaustionRevokesBothLocalAndSharedBudgets() {
        var value = JsonParser.parseString("""
                {"verified":true,"validUntil":"2099-01-01T00:00:00Z","usedCalls":2,"remainingCalls":8,"remainingUnits":1000}
                """).getAsJsonObject();
        var limits = new AgentPolicy.Quota(3, 999);
        assertTrue(TextQuota.permitsRenewal(limits, value));
        assertFalse(TextQuota.permitsRenewal(new AgentPolicy.Quota(2, 999), value));
        assertFalse(TextQuota.permitsRenewal(new AgentPolicy.Quota(3, 1000), value));
        value.addProperty("remainingCalls", 0);
        assertFalse(TextQuota.permitsRenewal(limits, value));
        value.addProperty("remainingCalls", 8);
        value.remove("usedCalls");
        assertFalse(TextQuota.permitsRenewal(limits, value));
    }

    @Test
    void disabledDeploymentDoesNotSendEvenWithAValidPolicy() throws Exception {
        ReflectionTestUtils.setField(model, "enabled", false);
        assertFalse(model.available(IntentModel.Feature.PLUS));
        assertFalse(model.mayRenew());
        assertEquals("DISABLED", model.probe(5, "PLUS", true).code());
        verify(model, never()).exchange(any());
        verify(quota, never()).post(anyString(), anyMap(), anyLong());
    }

    @Test
    void unverifiedAndZeroDailyCapDenyWithoutATransport() throws Exception {
        assertFalse(new TextQuota("http://localhost", "test", "qwen-plus", "2099-01-01T00:00:00Z").verified());
        assertFalse(new TextQuota("http://localhost", "test", AgentPolicy.MODEL, "2000-01-01T00:00:00Z").verified());
        assertThrows(IllegalStateException.class, () -> quota.reserve("id",
                new AgentPolicy.Quota(0, 0), "PLUS", 100, Long.MAX_VALUE));
        verify(quota, never()).post(anyString(), anyMap(), anyLong());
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
        verify(quota, times(2)).post(eq("reservations"), argThat(req ->
                AgentPolicy.MODEL.equals(req.get("model")) && "cloud".equals(req.get("env"))
                && req.get("dailyLimit").equals(20) && req.get("reserveTokens").equals(1000)), anyLong());
        verify(quota, times(1)).post(eq("settle"), argThat(req -> req.get("actual").equals(21L)), anyLong());
        assertEquals(1.0, runtime.metrics.get("roamly.voice.model.status").gauge().value());
    }

    @Test
    void denialStopsBothRolesBeforeModelCall() throws Exception {
        doReturn(JsonParser.parseString("{\"allowed\":false}").getAsJsonObject())
                .when(quota).post(anyString(), anyMap(), anyLong());
        assertFalse(model.probe(5, "PLUS", true).ok());
        assertFalse(model.probe(5, "FLASH", true).ok());
        verify(model, never()).exchange(any());
        verify(quota, times(1)).post(eq("reservations"), anyMap(), anyLong());
    }

    @Test
    void quotaExhaustionAndRateLimitDoNotRetryWithOtherRole() throws Exception {
        response(403, "{}");
        assertEquals("ALLOCATION_DENIED", model.probe(5, "PLUS", true).code());
        assertFalse(model.probe(5, "FLASH", true).ok());
        verify(model, times(1)).exchange(any());
        verify(quota, never()).post(eq("settle"), anyMap(), anyLong());
        assertEquals(0.0, runtime.metrics.get("roamly.voice.model.status").gauge().value());
    }

    @Test
    void temporaryRateLimitClosesBothRoles() throws Exception {
        response(429, "{}");
        assertEquals("RATE_LIMITED", model.probe(5, "PLUS", true).code());
        assertFalse(model.available(IntentModel.Feature.FLASH));
    }

    @Test
    void timeoutsPreserveOriginalReservation() throws Exception {
        doThrow(new HttpTimeoutException("offline")).when(model).exchange(any());
        assertFalse(model.probe(5, "PLUS", true).ok());
        verify(quota, never()).post(eq("settle"), anyMap(), anyLong());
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
        verify(lease, atLeast(2)).offline();
    }
}
