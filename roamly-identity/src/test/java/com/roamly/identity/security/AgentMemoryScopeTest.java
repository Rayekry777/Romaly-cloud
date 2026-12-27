package com.roamly.identity.security;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.roamly.infrastructure.security.ServiceRequestProof;

import org.junit.jupiter.api.*;
import org.springframework.data.redis.core.*;
import org.springframework.mock.web.*;

import tools.jackson.databind.json.JsonMapper;

import java.security.*;
import java.time.*;
import java.util.*;

/** 在本地签名测试中验证读写隔离、重放与载荷篡改拒绝。 */
class AgentMemoryScopeTest {
    private final String path = "/internal/v1/memory/expressions";
    private final byte[] payload = "{}".getBytes(java.nio.charset.StandardCharsets.UTF_8);
    private KeyPair pair;
    private StringRedisTemplate redis;

    @BeforeEach
    void create() throws Exception {
        pair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        redis = mock(StringRedisTemplate.class);
        @SuppressWarnings("unchecked")
        ValueOperations<String, String> ops = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(ops);
        when(ops.setIfAbsent(anyString(), eq("1"), any(Duration.class))).thenReturn(true, false);
    }

    private InternalServiceFilter filter(String caller, String scope) {
        String config =
                JsonMapper.builder()
                        .build()
                        .writeValueAsString(
                                Map.of(
                                        "test",
                                        Map.of(
                                                "caller",
                                                caller,
                                                "publicKey",
                                                Base64.getEncoder()
                                                        .encodeToString(
                                                                pair.getPublic().getEncoded()),
                                                "scopes",
                                                List.of(scope))));
        return new InternalServiceFilter(config, redis);
    }

    private MockHttpServletRequest signed(byte[] content) {
        return signed(path, content);
    }

    private MockHttpServletRequest signed(String path, byte[] content) {
        var request = new MockHttpServletRequest("POST", path);
        String trace = "00-12345678901234567890123456789012-1234567890123456-01";
        request.addHeader(ServiceRequestProof.CALLER, "roamly-voice");
        request.addHeader(ServiceRequestProof.REQUEST_ID, "id");
        request.addHeader("Authorization", "Bearer test");
        request.addHeader("traceparent", trace);
        request.setContent(content);
        request.addHeader(
                ServiceRequestProof.TOKEN,
                ServiceRequestProof.sign(
                        Base64.getEncoder().encodeToString(pair.getPrivate().getEncoded()),
                        "test",
                        new ServiceRequestProof.Request(
                                "roamly-identity",
                                "roamly-voice",
                                "POST",
                                path,
                                null,
                                "id",
                                trace,
                                "Bearer test",
                                null,
                                null,
                                payload),
                        Clock.systemUTC()));
        return request;
    }

    @Test
    void historyReadAndWriteAreSeparateAndBounded() throws Exception {
        String write = "/internal/v1/agent-history/save";
        String read = "/internal/v1/agent-history/lookup";
        assertThrows(IllegalArgumentException.class, () -> filter("roamly-trade","identity.history.read"));
        for (String scope : List.of("identity.memory.express", "identity.history.read", "identity.consumer.verify")) {
            var denied = new MockHttpServletResponse();
            filter("roamly-voice",scope).doFilter(signed(write,payload),denied,(r,s) -> fail());
            assertEquals(403,denied.getStatus());
        }
        var writer = filter("roamly-voice","identity.history.write");
        var denied = new MockHttpServletResponse();
        writer.doFilter(signed(read,payload),denied,(r,s) -> fail());
        assertEquals(403,denied.getStatus());
        var tooLarge = new MockHttpServletResponse();
        writer.doFilter(signed(write,new byte[65_537]),tooLarge,(r,s) -> fail());
        assertEquals(403,tooLarge.getStatus());
        var accepted = new MockHttpServletResponse();
        writer.doFilter(signed(write,payload),accepted,
                (r,s) -> assertArrayEquals(payload,(byte[])r.getAttribute("roamly.history.body")));
        assertEquals(200,accepted.getStatus());
        var replay = new MockHttpServletResponse();
        writer.doFilter(signed(write,payload),replay,(r,s) -> fail());
        assertEquals(401,replay.getStatus());
    }

    @Test
    void retentionPreviewRequiresItsOwnPlatformScopeAndSignedWindow() throws Exception {
        String caller = "roamly-platform";
        String scope = "identity.retention.preview";
        assertThrows(IllegalArgumentException.class, () -> filter("roamly-voice", scope));
        String path = "/internal/v1/agent-retention/90/7";
        String trace = "00-12345678901234567890123456789012-1234567890123456-01";
        var request = new MockHttpServletRequest("GET", path);
        request.addHeader(ServiceRequestProof.CALLER, caller);
        request.addHeader(ServiceRequestProof.REQUEST_ID, "id");
        request.addHeader("traceparent", trace);
        request.addHeader(ServiceRequestProof.TOKEN, ServiceRequestProof.sign(
                Base64.getEncoder().encodeToString(pair.getPrivate().getEncoded()), "test",
                new ServiceRequestProof.Request("roamly-identity", caller, "GET", path,
                        null, "id", trace, null, null, null, null), Clock.systemUTC()));
        var rejected = new MockHttpServletResponse();
        filter(caller, "identity.admin.verify").doFilter(request, rejected, (req, res) -> fail());
        assertEquals(403, rejected.getStatus());
        var accepted = new MockHttpServletResponse();
        filter(caller, scope).doFilter(request, accepted, (req, res) -> res.getWriter().write("ok"));
        assertEquals("ok", accepted.getContentAsString());
        request.setRequestURI("/internal/v1/agent-retention/90/6");
        var altered = new MockHttpServletResponse();
        filter(caller, scope).doFilter(request, altered, (req, res) -> fail());
        assertEquals(401, altered.getStatus());
    }

    @Test
    void identityCheckAloneCannotWriteAndOnlyVoiceHasMemoryScope() throws Exception {
        for (String permission : List.of("identity.consumer.verify", "identity.memory.read")) {
            var response = new MockHttpServletResponse();
            filter("roamly-voice", permission)
                    .doFilter(signed(payload), response, (req, res) -> fail());
            assertEquals(403, response.getStatus());
        }
        assertThrows(
                IllegalArgumentException.class,
                () -> filter("roamly-trade", "identity.memory.express"));
    }

    @Test
    void signedBodyAndNonceAreMandatory() throws Exception {
        var filter = filter("roamly-voice", "identity.memory.express");
        var response = new MockHttpServletResponse();
        filter.doFilter(signed(new byte[] {42}), response, (req, res) -> fail());
        assertEquals(401, response.getStatus());
        var valid = signed(payload);
        var first = new MockHttpServletResponse();
        filter.doFilter(
                valid,
                first,
                (req, res) ->
                        assertArrayEquals(
                                payload, (byte[]) req.getAttribute("roamly.memory.body")));
        assertEquals(200, first.getStatus());
        valid.setContent(payload);
        var second = new MockHttpServletResponse();
        filter.doFilter(valid, second, (req, res) -> fail());
        assertEquals(401, second.getStatus());
    }
}
