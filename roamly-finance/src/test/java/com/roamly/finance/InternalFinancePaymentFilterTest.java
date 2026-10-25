package com.roamly.finance;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.roamly.infrastructure.security.ServiceRequestProof;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.time.Clock;
import java.util.Base64;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import tools.jackson.databind.json.JsonMapper;

/** 固定finance支付命令的服务身份、范围、正文和重放门禁。 */
class InternalFinancePaymentFilterTest {
    private static final String PATH = "/internal/v1/payments/captures";
    private static final String TRACE = "00-12345678901234567890123456789012-1234567890123456-01";
    private static final String BODY = """
            {"orderId":"31","userId":"7","shopId":"4","amount":9900,
             "provider":"MOCK","scenario":"MOCK_FAILURE","occurredAt":"2026-10-25T10:30:15"}
            """;
    private final KeyPair keys = keys();

    @Test
    void allowsSignedBodyBoundCommandWithOptionalXid() throws Exception {
        FinanceInternalRequestNonceRepository nonces = mock(FinanceInternalRequestNonceRepository.class);
        when(nonces.claim(anyString(), anyString())).thenReturn(true);
        InternalFinancePaymentFilter filter = filter(nonces);
        var request = request(BODY, "payment-key-201", "192.168.126.129:8091:201");
        var response = new MockHttpServletResponse();
        var chain = new MockFilterChain();

        filter.doFilter(request, response, chain);

        assertNotNull(chain.getRequest());
        assertEquals("roamly-trade", chain.getRequest().getAttribute("roamly.service.caller"));
        assertEquals(TRACE, response.getHeader("traceparent"));
    }

    @Test
    void rejectsBodyTamperingAndReplay() throws Exception {
        FinanceInternalRequestNonceRepository nonces = mock(FinanceInternalRequestNonceRepository.class);
        when(nonces.claim(anyString(), anyString())).thenReturn(true);
        InternalFinancePaymentFilter filter = filter(nonces);
        var tampered = request(BODY, "payment-key-202", null);
        tampered.setContent(BODY.replace("9900", "9901")
                .getBytes(java.nio.charset.StandardCharsets.UTF_8));
        var tamperedResponse = new MockHttpServletResponse();
        filter.doFilter(tampered, tamperedResponse, new MockFilterChain());
        assertEquals(401, tamperedResponse.getStatus());

        when(nonces.claim(anyString(), anyString())).thenReturn(false);
        var replayResponse = new MockHttpServletResponse();
        filter.doFilter(request(BODY, "payment-key-203", null), replayResponse,
                new MockFilterChain());
        assertEquals(401, replayResponse.getStatus());
    }

    @Test
    void rejectsExternalAuthorizationAndMissingIdempotencyKey() throws Exception {
        FinanceInternalRequestNonceRepository nonces = mock(FinanceInternalRequestNonceRepository.class);
        when(nonces.claim(anyString(), anyString())).thenReturn(true);
        InternalFinancePaymentFilter filter = filter(nonces);
        var external = request(BODY, "payment-key-204", null);
        external.addHeader("Authorization", "Bearer external-token");
        var externalResponse = new MockHttpServletResponse();
        filter.doFilter(external, externalResponse, new MockFilterChain());
        assertEquals(403, externalResponse.getStatus());

        var missing = new MockHttpServletRequest("POST", PATH);
        var missingResponse = new MockHttpServletResponse();
        filter.doFilter(missing, missingResponse, new MockFilterChain());
        assertEquals(401, missingResponse.getStatus());
    }

    @Test
    void allowsSignedReadWithOrWithoutXidAndWithoutIdempotencyHeader() throws Exception {
        FinanceInternalRequestNonceRepository nonces = mock(FinanceInternalRequestNonceRepository.class);
        when(nonces.claim(anyString(), anyString())).thenReturn(true);
        InternalFinancePaymentFilter filter = filter(nonces);
        String key = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
        String path = "/internal/v1/payments/orders/31/resolutions/" + key;
        for (String xid : new String[] {null, "192.168.126.129:8091:301"}) {
            String requestId = xid == null ? "request-finance-resolution-31"
                    : "request-finance-resolution-31-global";
            var request = new MockHttpServletRequest("GET", path);
            request.addHeader(ServiceRequestProof.CALLER, "roamly-trade");
            request.addHeader(ServiceRequestProof.REQUEST_ID, requestId);
            request.addHeader("traceparent", TRACE);
            if (xid != null) {
                request.addHeader("TX_XID", xid);
                request.addHeader("TX_XID", xid);
            }
            var signed = new ServiceRequestProof.Request("roamly-finance", "roamly-trade", "GET",
                    path, null, requestId, TRACE, null, xid, null, new byte[0]);
            request.addHeader(ServiceRequestProof.TOKEN, ServiceRequestProof.sign(
                    Base64.getEncoder().encodeToString(keys.getPrivate().getEncoded()),
                    "trade-finance-v1", signed, Clock.systemUTC()));
            var response = new MockHttpServletResponse();
            var chain = new MockFilterChain();

            filter.doFilter(request, response, chain);

            assertNotNull(chain.getRequest());
            assertEquals("roamly-trade", chain.getRequest().getAttribute("roamly.service.caller"));
        }

        var conflicting = new MockHttpServletRequest("GET", path);
        conflicting.addHeader(ServiceRequestProof.CALLER, "roamly-trade");
        conflicting.addHeader(ServiceRequestProof.REQUEST_ID, "request-finance-resolution-conflict");
        conflicting.addHeader("traceparent", TRACE);
        conflicting.addHeader("TX_XID", "192.168.126.129:8091:302");
        conflicting.addHeader("TX_XID", "192.168.126.129:8091:303");
        var conflictingSigned = new ServiceRequestProof.Request("roamly-finance", "roamly-trade",
                "GET", path, null, "request-finance-resolution-conflict", TRACE, null,
                "192.168.126.129:8091:302", null, new byte[0]);
        conflicting.addHeader(ServiceRequestProof.TOKEN, ServiceRequestProof.sign(
                Base64.getEncoder().encodeToString(keys.getPrivate().getEncoded()),
                "trade-finance-v1", conflictingSigned, Clock.systemUTC()));
        var rejected = new MockHttpServletResponse();
        filter.doFilter(conflicting, rejected, new MockFilterChain());
        assertEquals(403, rejected.getStatus());
    }

    private InternalFinancePaymentFilter filter(FinanceInternalRequestNonceRepository nonces) {
        var trust = JsonMapper.builder().build().createObjectNode();
        var key = trust.putObject("trade-finance-v1");
        key.put("caller", "roamly-trade");
        key.put("publicKey", Base64.getEncoder().encodeToString(keys.getPublic().getEncoded()));
        key.putArray("scopes").add("finance.payment.write");
        return new InternalFinancePaymentFilter(trust.toString(), nonces);
    }

    private MockHttpServletRequest request(String body, String idempotencyKey, String xid) {
        byte[] bytes = body.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        var request = new MockHttpServletRequest("POST", PATH);
        request.setContent(bytes);
        request.setContentType("application/json");
        request.addHeader(ServiceRequestProof.CALLER, "roamly-trade");
        request.addHeader(ServiceRequestProof.REQUEST_ID, "request-finance-payment-31");
        request.addHeader("traceparent", TRACE);
        request.addHeader("Idempotency-Key", idempotencyKey);
        if (xid != null) {
            request.addHeader("TX_XID", xid);
        }
        var signed = new ServiceRequestProof.Request("roamly-finance", "roamly-trade", "POST",
                PATH, null, "request-finance-payment-31", TRACE, null, xid, idempotencyKey, bytes);
        request.addHeader(ServiceRequestProof.TOKEN, ServiceRequestProof.sign(
                Base64.getEncoder().encodeToString(keys.getPrivate().getEncoded()),
                "trade-finance-v1", signed, Clock.systemUTC()));
        return request;
    }

    private KeyPair keys() {
        try {
            return KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        } catch (Exception exception) {
            throw new IllegalStateException(exception);
        }
    }
}
