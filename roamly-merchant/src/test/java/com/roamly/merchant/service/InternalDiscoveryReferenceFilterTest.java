package com.roamly.merchant.service;

import com.roamly.merchant.security.InternalServiceFilter;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.roamly.infrastructure.security.ServiceRequestProof;
import java.security.KeyPairGenerator;
import java.time.Clock;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import tools.jackson.databind.json.JsonMapper;

class InternalDiscoveryReferenceFilterTest {
    private static final String TRACE =
            "00-92345678901234567890123456789012-9234567890123456-01";

    @SuppressWarnings("unchecked")
    @Test
    void acceptsOnlyDiscoveryCallerScopeAndExactReadShapes() throws Exception {
        var pair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        String privateKey = Base64.getEncoder().encodeToString(pair.getPrivate().getEncoded());
        String config = JsonMapper.builder().build().writeValueAsString(Map.of("discovery-v1", Map.of(
                "caller", "roamly-discovery",
                "publicKey", Base64.getEncoder().encodeToString(pair.getPublic().getEncoded()),
                "scopes", List.of("merchant.discovery.reference-read"))));
        var redis = mock(StringRedisTemplate.class);
        ValueOperations<String, String> values = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(values);
        when(values.setIfAbsent(anyString(), eq("1"), any(Duration.class))).thenReturn(true);
        var filter = new InternalServiceFilter(config, redis);

        for (String target : List.of("/internal/v1/discovery/cities",
                "/internal/v1/discovery/shop-types",
                "/internal/v1/discovery/location-context?longitude=120.1&latitude=30.2",
                "/internal/v1/discovery/bootstrap/shops?afterId=0&limit=200")) {
            String[] parts = target.split("\\?", 2);
            String query = parts.length == 2 ? parts[1] : null;
            MockHttpServletRequest request = signed(parts[0], query, privateKey, target.hashCode());
            var response = new MockHttpServletResponse();
            filter.doFilter(request, response,
                    (req, res) -> ((MockHttpServletResponse) res).setStatus(204));
            assertEquals(204, response.getStatus(), target);
        }

        MockHttpServletRequest wrongQuery = signed("/internal/v1/discovery/location-context",
                "latitude=30.2&longitude=120.1", privateKey, 99);
        var denied = new MockHttpServletResponse();
        filter.doFilter(wrongQuery, denied, (req, res) -> {});
        assertEquals(403, denied.getStatus());
        assertTrue(denied.getContentAsString().contains("SERVICE_SCOPE_DENIED"));
    }

    private static MockHttpServletRequest signed(String path, String query, String privateKey, int suffix) {
        String requestId = "discovery-" + Math.abs(suffix);
        var proofRequest = new ServiceRequestProof.Request("roamly-merchant", "roamly-discovery",
                "GET", path, query, requestId, TRACE, null, null, null, null);
        String proof = ServiceRequestProof.sign(privateKey, "discovery-v1", proofRequest, Clock.systemUTC());
        var request = new MockHttpServletRequest("GET", path);
        request.setQueryString(query);
        request.addHeader(ServiceRequestProof.CALLER, "roamly-discovery");
        request.addHeader(ServiceRequestProof.REQUEST_ID, requestId);
        request.addHeader(ServiceRequestProof.TOKEN, proof);
        request.addHeader("traceparent", TRACE);
        return request;
    }
}
