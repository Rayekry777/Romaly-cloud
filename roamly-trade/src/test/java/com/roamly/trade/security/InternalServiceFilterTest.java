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
import java.nio.charset.StandardCharsets;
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
    void voiceProposalRequiresBothServiceAndUserAndCannotBeReplayed() throws Exception {
        var pair = keys();
        var trust = JsonMapper.builder().build().createObjectNode();
        trust.putObject("voice-test").put("caller", "roamly-voice")
                .put("publicKey", encoded(pair.getPublic().getEncoded()))
                .putArray("scopes").add("trade.voice.propose");
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        @SuppressWarnings("unchecked")
        ValueOperations<String, String> values = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(values);
        when(values.setIfAbsent(anyString(), anyString(), any())).thenReturn(true, false);
        var filter = new InternalServiceFilter(trust.toString(), redis);
        String path = "/internal/v1/voice/proposals";
        var template = new feign.RequestTemplate().method("POST").uri(path)
                .header(ServiceRequestProof.REQUEST_ID, "voice-request").header("traceparent", TRACE)
                .header("Authorization", "Bearer test-user").body("{}");
        new com.roamly.clients.trade.VoiceProposalConfiguration()
                .voiceSigner("voice-test", encoded(pair.getPrivate().getEncoded())).apply(template);
        for (int expected : new int[]{200, 401, 403}) {
            var request = new MockHttpServletRequest("POST", path);
            template.headers().forEach((name, valuesList) ->
                    valuesList.forEach(value -> request.addHeader(name, value)));
            if (expected == 403) request.removeHeader("Authorization");
            request.setContent(template.body());
            var response = new MockHttpServletResponse();
            var chain = new MockFilterChain();
            filter.doFilter(request, response, chain);
            assertEquals(expected, response.getStatus());
            if (expected == 200) assertNotNull(chain.getRequest());
        }
    }

    @Test
    void isolatesMerchantEligibilityAndProductOrderScopes() throws Exception {
        KeyPair merchant = keys();
        KeyPair product = keys();
        KeyPair finance = keys();
        KeyPair managedFinance = keys();
        KeyPair refundReader = keys();
        KeyPair financeSummary = keys();
        KeyPair support = keys();
        var trust = JsonMapper.builder().build().createObjectNode();
        trust.putObject("merchant-trade-review-v1")
                .put("caller", "roamly-merchant")
                .put("publicKey", encoded(merchant.getPublic().getEncoded()))
                .putArray("scopes").add("trade.consumption-eligibility.read");
        trust.putObject("product-trade-order-v1")
                .put("caller", "roamly-product")
                .put("publicKey", encoded(product.getPublic().getEncoded()))
                .putArray("scopes").add("trade.product-order.read");
        trust.putObject("finance-trade-refund-v1")
                .put("caller", "roamly-finance")
                .put("publicKey", encoded(finance.getPublic().getEncoded()))
                .putArray("scopes").add("trade.refund.write");
        trust.putObject("finance-trade-managed-refund-v1")
                .put("caller", "roamly-finance")
                .put("publicKey", encoded(managedFinance.getPublic().getEncoded()))
                .putArray("scopes").add("trade.refund.managed.write");
        trust.putObject("finance-trade-refund-read-v1")
                .put("caller", "roamly-finance")
                .put("publicKey", encoded(refundReader.getPublic().getEncoded()))
                .putArray("scopes").add("trade.refund.read");
        trust.putObject("finance-trade-summary-v1")
                .put("caller", "roamly-finance")
                .put("publicKey", encoded(financeSummary.getPublic().getEncoded()))
                .putArray("scopes").add("trade.finance-summary.read");
        trust.putObject("support-trade-context-v1")
                .put("caller", "roamly-support")
                .put("publicKey", encoded(support.getPublic().getEncoded()))
                .putArray("scopes").add("trade.support-context.read");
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
        assertRefundAllowed(filter, finance, "finance-trade-refund-v1",
                "/internal/v1/refunds/reservations", "refund-key-001");
        assertRefundAllowed(filter, finance, "finance-trade-refund-v1",
                "/internal/v1/refunds/decisions", "decision-key-001");
        assertRefundAllowed(filter, finance, "finance-trade-refund-v1",
                "/internal/v1/refunds/results", "result-key-001");
        assertRefundAllowed(filter, managedFinance, "finance-trade-managed-refund-v1",
                "/internal/v1/refunds/managed-reservations", "managed-key-001");
        String consumerOrderPath =
                "/internal/v1/refund-read/consumers/7/vouchers/81/order";
        assertAllowed(filter, refundReader, "finance-trade-refund-read-v1",
                "roamly-finance", consumerOrderPath);
        String summaryPath =
                "/internal/v1/finance/shops/31/days/2026-10-27/redemptions";
        assertAllowed(filter, financeSummary, "finance-trade-summary-v1",
                "roamly-finance", summaryPath);
        assertSupportContextAllowed(filter, support,
                "/internal/v1/support/consumer-trade-context", "userId");
        assertSupportContextAllowed(filter, support,
                "/internal/v1/support/merchant-trade-context", "shopId");
        assertDenied(filter, product, "product-trade-order-v1", "roamly-product",
                "/internal/v1/consumption-eligibility/users/7/shops/10");
        assertDenied(filter, merchant, "merchant-trade-review-v1", "roamly-merchant",
                "/internal/v1/products/31/order-existence");
        assertDenied(filter, finance, "finance-trade-refund-v1", "roamly-finance",
                "/internal/v1/products/31/order-existence");
        assertDenied(filter, finance, "finance-trade-refund-v1", "roamly-finance",
                summaryPath);
        assertDenied(filter, financeSummary, "finance-trade-summary-v1", "roamly-finance",
                "/internal/v1/refunds/reservations");
        assertDenied(filter, finance, "finance-trade-refund-v1", "roamly-finance",
                "/internal/v1/refunds/managed-reservations");
        assertDenied(filter, managedFinance, "finance-trade-managed-refund-v1",
                "roamly-finance", "/internal/v1/refunds/reservations");
        assertDenied(filter, finance, "finance-trade-refund-v1", "roamly-finance",
                consumerOrderPath);
        assertDenied(filter, financeSummary, "finance-trade-summary-v1", "roamly-finance",
                "/internal/v1/support/consumer-trade-context");
    }

    private void assertSupportContextAllowed(InternalServiceFilter filter, KeyPair keys,
            String path, String ownerField) throws Exception {
        byte[] body = ("{\"" + ownerField + "\":\"7\",\"orderId\":\"71\"}")
                .getBytes(StandardCharsets.UTF_8);
        MockHttpServletRequest request = new MockHttpServletRequest("POST", path);
        request.setContent(body);
        request.addHeader(ServiceRequestProof.CALLER, "roamly-support");
        request.addHeader(ServiceRequestProof.REQUEST_ID, "request-support-trade-context");
        request.addHeader("traceparent", TRACE);
        var signed = new ServiceRequestProof.Request("roamly-trade", "roamly-support",
                "POST", path, null, "request-support-trade-context", TRACE,
                null, null, null, body);
        request.addHeader(ServiceRequestProof.TOKEN, ServiceRequestProof.sign(
                encoded(keys.getPrivate().getEncoded()), "support-trade-context-v1",
                signed, Clock.systemUTC()));
        var chain = new MockFilterChain();
        filter.doFilter(request, new MockHttpServletResponse(), chain);
        assertNotNull(chain.getRequest());
        assertEquals(new String(body, StandardCharsets.UTF_8),
                new String(chain.getRequest().getInputStream().readAllBytes(),
                        StandardCharsets.UTF_8));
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

    private void assertRefundAllowed(InternalServiceFilter filter, KeyPair keys,
            String keyId, String path, String idempotencyKey) throws Exception {
        byte[] body = "{\"refundId\":\"91\",\"userId\":\"7\"}"
                .getBytes(StandardCharsets.UTF_8);
        MockHttpServletRequest request = new MockHttpServletRequest("POST", path);
        request.setContent(body);
        request.addHeader(ServiceRequestProof.CALLER, "roamly-finance");
        request.addHeader(ServiceRequestProof.REQUEST_ID, "request-" + keyId);
        request.addHeader("traceparent", TRACE);
        request.addHeader("TX_XID", "192.168.126.129:8091:501");
        request.addHeader("Idempotency-Key", idempotencyKey);
        var signed = new ServiceRequestProof.Request("roamly-trade", "roamly-finance",
                "POST", path, null, "request-" + keyId, TRACE, null,
                "192.168.126.129:8091:501", idempotencyKey, body);
        request.addHeader(ServiceRequestProof.TOKEN, ServiceRequestProof.sign(
                encoded(keys.getPrivate().getEncoded()), keyId, signed, Clock.systemUTC()));
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();

        filter.doFilter(request, response, chain);

        assertNotNull(chain.getRequest());
        assertEquals(new String(body, StandardCharsets.UTF_8),
                new String(chain.getRequest().getInputStream().readAllBytes(), StandardCharsets.UTF_8));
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
