package com.roamly.trade;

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
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import tools.jackson.databind.json.JsonMapper;

class InternalServiceFilterTest {
    private static final String TRACE = "00-12345678901234567890123456789012-1234567890123456-01";

    @Test
    void isolatesMerchantEligibilityAndProductOrderScopes() throws Exception {
        KeyPair merchant = keys();
        KeyPair product = keys();
        var trust = JsonMapper.builder().build().createObjectNode();
        trust.putObject("merchant-trade-review-v1")
                .put("caller", "roamly-merchant")
                .put("publicKey", encoded(merchant.getPublic().getEncoded()))
                .putArray("scopes").add("trade.consumption-eligibility.read");
        trust.putObject("product-trade-order-v1")
                .put("caller", "roamly-product")
                .put("publicKey", encoded(product.getPublic().getEncoded()))
                .putArray("scopes").add("trade.product-order.read");
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        @SuppressWarnings("unchecked")
        ValueOperations<String, String> values = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(values);
        when(values.setIfAbsent(anyString(), anyString(), any())).thenReturn(true);
        InternalServiceFilter filter = new InternalServiceFilter(trust.toString(), redis);

        assertAllowed(filter, product, "product-trade-order-v1", "roamly-product",
                "/internal/v1/products/31/order-existence");
        assertAllowed(filter, merchant, "merchant-trade-review-v1", "roamly-merchant",
                "/internal/v1/consumption-eligibility/users/7/shops/10");
        assertDenied(filter, product, "product-trade-order-v1", "roamly-product",
                "/internal/v1/consumption-eligibility/users/7/shops/10");
        assertDenied(filter, merchant, "merchant-trade-review-v1", "roamly-merchant",
                "/internal/v1/products/31/order-existence");
    }

    private void assertAllowed(InternalServiceFilter filter, KeyPair keys, String keyId,
            String caller, String path) throws Exception {
        MockHttpServletRequest request = request(keys, keyId, caller, path);
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();
        filter.doFilter(request, response, chain);
        assertNotNull(chain.getRequest());
    }

    private void assertDenied(InternalServiceFilter filter, KeyPair keys, String keyId,
            String caller, String path) throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(request(keys, keyId, caller, path), response, new MockFilterChain());
        assertEquals(403, response.getStatus());
    }

    private MockHttpServletRequest request(KeyPair keys, String keyId, String caller, String path) {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", path);
        request.addHeader(ServiceRequestProof.CALLER, caller);
        request.addHeader(ServiceRequestProof.REQUEST_ID, "request-" + keyId);
        request.addHeader("traceparent", TRACE);
        var signed = new ServiceRequestProof.Request("roamly-trade", caller, "GET", path,
                null, "request-" + keyId, TRACE, null, null, null, null);
        request.addHeader(ServiceRequestProof.TOKEN,
                ServiceRequestProof.sign(encoded(keys.getPrivate().getEncoded()), keyId, signed, Clock.systemUTC()));
        return request;
    }

    private KeyPair keys() {
        try { return KeyPairGenerator.getInstance("Ed25519").generateKeyPair(); }
        catch (Exception exception) { throw new IllegalStateException(exception); }
    }

    private String encoded(byte[] value) {
        return Base64.getEncoder().encodeToString(value);
    }
}
