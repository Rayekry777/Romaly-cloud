package com.roamly.merchant.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.roamly.infrastructure.security.ServiceRequestProof;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.time.Clock;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import tools.jackson.databind.json.JsonMapper;

class InternalAfterSalesFilterTest {
    private static final String TRACE =
            "00-12345678901234567890123456789012-1234567890123456-01";

    @Test
    void bindsEachAfterSalesPathToItsDedicatedFinanceScopeAndExternalBearer() throws Exception {
        for (var contract : List.of(
                Map.entry(InternalServiceFilter.AFTER_SALES_ACCESS_PATH, "merchant.after-sales.access"),
                Map.entry(InternalServiceFilter.AFTER_SALES_READER_PATH, "merchant.after-sales.read"),
                Map.entry(InternalServiceFilter.AFTER_SALES_CREATOR_PATH, "merchant.after-sales.create"))) {
            KeyPair pair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
            InternalServiceFilter filter = filter(pair, contract.getValue());
            MockHttpServletRequest request = request(pair, contract.getValue(), contract.getKey(), true);
            var chain = new MockFilterChain();

            filter.doFilter(request, new MockHttpServletResponse(), chain);

            assertNotNull(chain.getRequest());

            MockHttpServletResponse wrongPath = new MockHttpServletResponse();
            String other = contract.getKey().equals(InternalServiceFilter.AFTER_SALES_ACCESS_PATH)
                    ? InternalServiceFilter.AFTER_SALES_READER_PATH
                    : InternalServiceFilter.AFTER_SALES_ACCESS_PATH;
            filter.doFilter(request(pair, contract.getValue(), other, true), wrongPath,
                    new MockFilterChain());
            assertEquals(403, wrongPath.getStatus());

            MockHttpServletResponse noBearer = new MockHttpServletResponse();
            filter.doFilter(request(pair, contract.getValue(), contract.getKey(), false), noBearer,
                    new MockFilterChain());
            assertEquals(403, noBearer.getStatus());
        }
    }

    @SuppressWarnings("unchecked")
    private InternalServiceFilter filter(KeyPair pair, String scope) {
        String trust = JsonMapper.builder().build().writeValueAsString(Map.of("finance-v1", Map.of(
                "caller", "roamly-finance",
                "publicKey", Base64.getEncoder().encodeToString(pair.getPublic().getEncoded()),
                "scopes", List.of(scope))));
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        ValueOperations<String, String> values = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(values);
        when(values.setIfAbsent(anyString(), anyString(), any())).thenReturn(true);
        return new InternalServiceFilter(trust, redis);
    }

    private MockHttpServletRequest request(KeyPair pair, String scope, String path,
            boolean bearer) {
        String requestId = "request-" + scope.substring(scope.lastIndexOf('.') + 1)
                + "-" + path.substring(path.lastIndexOf('-') + 1);
        String authorization = bearer ? "Bearer merchant-token" : null;
        var signed = new ServiceRequestProof.Request("roamly-merchant", "roamly-finance",
                "GET", path, null, requestId, TRACE, authorization, null, null, null);
        String proof = ServiceRequestProof.sign(
                Base64.getEncoder().encodeToString(pair.getPrivate().getEncoded()),
                "finance-v1", signed, Clock.systemUTC());
        var request = new MockHttpServletRequest("GET", path);
        request.addHeader(ServiceRequestProof.CALLER, "roamly-finance");
        request.addHeader(ServiceRequestProof.REQUEST_ID, requestId);
        request.addHeader(ServiceRequestProof.TOKEN, proof);
        request.addHeader("traceparent", TRACE);
        if (bearer) request.addHeader("Authorization", authorization);
        return request;
    }
}
