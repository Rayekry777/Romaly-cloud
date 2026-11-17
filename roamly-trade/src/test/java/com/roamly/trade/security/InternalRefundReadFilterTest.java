package com.roamly.trade.security;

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

class InternalRefundReadFilterTest {
    private static final String TRACE =
            "00-22345678901234567890123456789012-2234567890123456-01";

    @Test
    void allowsOnlyExactFinanceReadScopeWithoutExternalOrTransactionContext() throws Exception {
        KeyPair pair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        InternalServiceFilter filter = filter(pair, InternalServiceFilter.REFUND_READ_SCOPE);
        for (String path : List.of(
                "/internal/v1/refunds/merchant-candidates/shops/9/keys/0/" + "a".repeat(64),
                "/internal/v1/refunds/order-references/71-72",
                "/internal/v1/refunds/voucher-code-resolutions/shops/9/hashes/" + "b".repeat(64))) {
            var chain = new MockFilterChain();
            filter.doFilter(request(pair, path), new MockHttpServletResponse(), chain);
            assertNotNull(chain.getRequest(), path);
        }

        InternalServiceFilter writeOnly = filter(pair, "trade.refund.write");
        MockHttpServletResponse denied = new MockHttpServletResponse();
        writeOnly.doFilter(request(pair, "/internal/v1/refunds/order-references/71"), denied,
                new MockFilterChain());
        assertEquals(403, denied.getStatus());

        MockHttpServletRequest withBearer = request(pair,
                "/internal/v1/refunds/order-references/71");
        withBearer.addHeader("Authorization", "Bearer external");
        MockHttpServletResponse forbiddenContext = new MockHttpServletResponse();
        filter.doFilter(withBearer, forbiddenContext, new MockFilterChain());
        assertEquals(403, forbiddenContext.getStatus());
    }

    @SuppressWarnings("unchecked")
    private InternalServiceFilter filter(KeyPair pair, String scope) {
        String trust = JsonMapper.builder().build().writeValueAsString(Map.of("finance-read-v1", Map.of(
                "caller", "roamly-finance",
                "publicKey", Base64.getEncoder().encodeToString(pair.getPublic().getEncoded()),
                "scopes", List.of(scope))));
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        ValueOperations<String, String> values = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(values);
        when(values.setIfAbsent(anyString(), anyString(), any())).thenReturn(true);
        return new InternalServiceFilter(trust, redis);
    }

    private MockHttpServletRequest request(KeyPair pair, String path) {
        String requestId = "request-" + Integer.toUnsignedString(path.hashCode());
        var signed = new ServiceRequestProof.Request("roamly-trade", "roamly-finance",
                "GET", path, null, requestId, TRACE, null, null, null, null);
        String proof = ServiceRequestProof.sign(
                Base64.getEncoder().encodeToString(pair.getPrivate().getEncoded()),
                "finance-read-v1", signed, Clock.systemUTC());
        var request = new MockHttpServletRequest("GET", path);
        request.addHeader(ServiceRequestProof.CALLER, "roamly-finance");
        request.addHeader(ServiceRequestProof.REQUEST_ID, requestId);
        request.addHeader(ServiceRequestProof.TOKEN, proof);
        request.addHeader("traceparent", TRACE);
        return request;
    }
}
