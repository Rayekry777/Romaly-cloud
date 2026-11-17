package com.roamly.product.security;

import com.roamly.product.repository.ProductInternalRequestNonceRepository;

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

class InternalProductTradeFilterTest {
    private static final String TRACE = "00-12345678901234567890123456789012-1234567890123456-01";
    private final KeyPair keys = keys();

    @Test
    void allowsSignedReadAndBodyBoundCommand() throws Exception {
        ProductInternalRequestNonceRepository nonces = mock(ProductInternalRequestNonceRepository.class);
        when(nonces.claim(anyString(), anyString())).thenReturn(true);
        InternalProductTradeFilter filter = filter("product.trade.read", "product.trade.write", nonces);

        var read = request("GET", "/internal/v1/products/31/purchase-snapshot", null, null);
        var readChain = new MockFilterChain();
        filter.doFilter(read, new MockHttpServletResponse(), readChain);
        assertNotNull(readChain.getRequest());

        var redemptionRead = request("GET", "/internal/v1/products/31/redemption-snapshot", null, null);
        var redemptionChain = new MockFilterChain();
        filter.doFilter(redemptionRead, new MockHttpServletResponse(), redemptionChain);
        assertNotNull(redemptionChain.getRequest());

        var orderRead = request("GET", "/internal/v1/products/31/order-summary", null, null);
        var orderChain = new MockFilterChain();
        filter.doFilter(orderRead, new MockHttpServletResponse(), orderChain);
        assertNotNull(orderChain.getRequest());

        var batch = request("GET", "/internal/v1/products/order-presentations/31-32", null, null);
        var batchChain = new MockFilterChain();
        filter.doFilter(batch, new MockHttpServletResponse(), batchChain);
        assertNotNull(batchChain.getRequest());

        var write = request("POST", "/internal/v1/products/31/stock-reservations",
                "reserve-order-31", "{\"quantity\":2}");
        var writeChain = new MockFilterChain();
        filter.doFilter(write, new MockHttpServletResponse(), writeChain);
        assertNotNull(writeChain.getRequest());

        var globalCommit = request("POST", "/internal/v1/products/outbox/global-commits",
                "product-global-commit-31", "{\"xid\":\"192.168.0.10:8091:987654321\"}");
        var globalCommitChain = new MockFilterChain();
        filter.doFilter(globalCommit, new MockHttpServletResponse(), globalCommitChain);
        assertNotNull(globalCommitChain.getRequest());
    }

    @Test
    void allowsSignedCommandXidAndRejectsXidOnRead() throws Exception {
        ProductInternalRequestNonceRepository nonces = mock(ProductInternalRequestNonceRepository.class);
        when(nonces.claim(anyString(), anyString())).thenReturn(true);
        InternalProductTradeFilter filter = filter("product.trade.read", "product.trade.write", nonces);

        var command = request("POST", "/internal/v1/products/31/stock-reservations",
                "reserve-order-31-xid", "{\"quantity\":2,\"expectedVersion\":4}",
                "192.168.0.10:8091:987654321");
        var commandChain = new MockFilterChain();
        filter.doFilter(command, new MockHttpServletResponse(), commandChain);
        assertNotNull(commandChain.getRequest());

        var read = request("GET", "/internal/v1/products/31/purchase-snapshot",
                null, null, "192.168.0.10:8091:987654322");
        var readResponse = new MockHttpServletResponse();
        filter.doFilter(read, readResponse, new MockFilterChain());
        assertEquals(403, readResponse.getStatus());

        var commit = request("POST", "/internal/v1/products/outbox/global-commits",
                "product-global-commit-31", "{\"xid\":\"192.168.0.10:8091:987654321\"}",
                "192.168.0.10:8091:987654321");
        var commitResponse = new MockHttpServletResponse();
        filter.doFilter(commit, commitResponse, new MockFilterChain());
        assertEquals(403, commitResponse.getStatus());
    }

    @Test
    void isolatesReadAndWriteScopes() throws Exception {
        ProductInternalRequestNonceRepository nonces = mock(ProductInternalRequestNonceRepository.class);
        when(nonces.claim(anyString(), anyString())).thenReturn(true);
        InternalProductTradeFilter readOnly = filter("product.trade.read", null, nonces);
        MockHttpServletResponse response = new MockHttpServletResponse();
        readOnly.doFilter(request("POST", "/internal/v1/products/31/stock-restorations",
                "restore-order-31", "{\"quantity\":1}"), response, new MockFilterChain());
        assertEquals(403, response.getStatus());
    }

    @Test
    void rejectsBodyTamperingAndReplay() throws Exception {
        ProductInternalRequestNonceRepository nonces = mock(ProductInternalRequestNonceRepository.class);
        when(nonces.claim(anyString(), anyString())).thenReturn(false);
        InternalProductTradeFilter filter = filter("product.trade.write", null, nonces);
        MockHttpServletRequest replay = request("POST", "/internal/v1/products/31/sales-confirmations",
                "sold-order-31", "{\"quantity\":1}");
        MockHttpServletResponse replayResponse = new MockHttpServletResponse();
        filter.doFilter(replay, replayResponse, new MockFilterChain());
        assertEquals(401, replayResponse.getStatus());

        when(nonces.claim(anyString(), anyString())).thenReturn(true);
        MockHttpServletRequest tampered = request("POST", "/internal/v1/products/31/sales-confirmations",
                "sold-order-32", "{\"quantity\":1}");
        tampered.setContent("{\"quantity\":2}".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        MockHttpServletResponse tamperedResponse = new MockHttpServletResponse();
        filter.doFilter(tampered, tamperedResponse, new MockFilterChain());
        assertEquals(401, tamperedResponse.getStatus());
    }

    private InternalProductTradeFilter filter(String first, String second,
            ProductInternalRequestNonceRepository nonces) {
        var trust = JsonMapper.builder().build().createObjectNode();
        var key = trust.putObject("trade-product-v1");
        key.put("caller", "roamly-trade");
        key.put("publicKey", Base64.getEncoder().encodeToString(keys.getPublic().getEncoded()));
        var scopes = key.putArray("scopes").add(first);
        if (second != null) scopes.add(second);
        return new InternalProductTradeFilter(trust.toString(), nonces);
    }

    private MockHttpServletRequest request(String method, String path, String idempotencyKey, String body) {
        return request(method, path, idempotencyKey, body, null);
    }

    private MockHttpServletRequest request(String method, String path, String idempotencyKey,
            String body, String xid) {
        byte[] bytes = body == null ? new byte[0] : body.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        MockHttpServletRequest request = new MockHttpServletRequest(method, path);
        request.setContent(bytes);
        request.setContentType("application/json");
        request.addHeader(ServiceRequestProof.CALLER, "roamly-trade");
        request.addHeader(ServiceRequestProof.REQUEST_ID, "request-product-trade-31");
        request.addHeader("traceparent", TRACE);
        if (idempotencyKey != null) request.addHeader("Idempotency-Key", idempotencyKey);
        if (xid != null) request.addHeader("TX_XID", xid);
        var signed = new ServiceRequestProof.Request("roamly-product", "roamly-trade", method, path,
                null, "request-product-trade-31", TRACE, null, xid, idempotencyKey, bytes);
        request.addHeader(ServiceRequestProof.TOKEN, ServiceRequestProof.sign(
                Base64.getEncoder().encodeToString(keys.getPrivate().getEncoded()),
                "trade-product-v1", signed, Clock.systemUTC()));
        return request;
    }

    private KeyPair keys() {
        try { return KeyPairGenerator.getInstance("Ed25519").generateKeyPair(); }
        catch (Exception exception) { throw new IllegalStateException(exception); }
    }
}
