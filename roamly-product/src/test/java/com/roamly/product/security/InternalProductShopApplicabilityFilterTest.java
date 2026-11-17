package com.roamly.product.security;

import com.roamly.product.repository.ProductInternalRequestNonceRepository;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.roamly.infrastructure.security.ServiceRequestProof;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.time.Clock;
import java.util.Base64;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class InternalProductShopApplicabilityFilterTest {
    private static final String TRACE = "00-12345678901234567890123456789012-1234567890123456-01";
    private final KeyPair keys = keys();
    private final ProductInternalRequestNonceRepository nonces = mock(ProductInternalRequestNonceRepository.class);

    @Test void signedReadPassesWithPersistentReplayClaim() throws Exception {
        when(nonces.claim(anyString(), anyString())).thenReturn(true);
        var chain = new MockFilterChain(); var response = new MockHttpServletResponse();
        filter().doFilter(request(), response, chain);
        assertNotNull(chain.getRequest()); assertEquals(200, response.getStatus());
        verify(nonces).claim(eq("roamly-merchant"), anyString());
        assertEquals(TRACE, response.getHeader("traceparent"));
    }

    @Test void unsignedTamperedAndReplayAreDenied() throws Exception {
        var anonymous = new MockHttpServletRequest("GET", "/internal/v1/products/31/applicable-shops");
        assertEquals(401, status(anonymous));
        var tampered = request(); tampered.setRequestURI("/internal/v1/products/32/applicable-shops");
        assertEquals(401, status(tampered));
        when(nonces.claim(anyString(), anyString())).thenReturn(false);
        assertEquals(401, status(request()));
        var duplicate = request(); duplicate.addHeader("traceparent", TRACE);
        assertEquals(401, status(duplicate));
    }

    @Test void forbidsBearerXidIdempotencyQueryBodyAndWrite() throws Exception {
        for (String header : java.util.List.of("Authorization", "TX_XID", "Idempotency-Key")) {
            var request = request(); request.addHeader(header, "not-allowed"); assertEquals(403, status(request));
        }
        var query = request(); query.setQueryString("ignored=1"); assertEquals(403, status(query));
        var body = request(); body.setContent("{}".getBytes()); assertEquals(403, status(body));
        var post = request(); post.setMethod("POST"); assertEquals(403, status(post));
        verifyNoInteractions(nonces);
    }

    @Test void unavailableNonceStoreFailsClosedAndTrustCannotHaveOtherScope() throws Exception {
        when(nonces.claim(anyString(), anyString())).thenThrow(new DataAccessResourceFailureException("unavailable"));
        assertEquals(503, status(request()));
        assertThrows(IllegalArgumentException.class, () -> new InternalProductShopApplicabilityFilter(trust("product.trade.read"), nonces));
    }

    @Test void unrelatedProductRoutesRemainOutsideThisFilter() throws Exception {
        var chain = new MockFilterChain();
        filter().doFilter(new MockHttpServletRequest("GET", "/v1/voucher-products/31"), new MockHttpServletResponse(), chain);
        assertNotNull(chain.getRequest()); verifyNoInteractions(nonces);
    }

    private int status(MockHttpServletRequest request) throws Exception {
        var response = new MockHttpServletResponse(); filter().doFilter(request, response, new MockFilterChain()); return response.getStatus();
    }
    private InternalProductShopApplicabilityFilter filter() { return new InternalProductShopApplicabilityFilter(trust(InternalProductShopApplicabilityFilter.SCOPE), nonces); }
    private String trust(String scope) {
        return "{\"merchant-applicability-v1\":{\"caller\":\"roamly-merchant\",\"publicKey\":\""
                + Base64.getEncoder().encodeToString(keys.getPublic().getEncoded()) + "\",\"scopes\":[\"" + scope + "\"]}}";
    }
    private MockHttpServletRequest request() {
        var request = new MockHttpServletRequest("GET", "/internal/v1/products/31/applicable-shops");
        request.addHeader(ServiceRequestProof.CALLER, "roamly-merchant");
        request.addHeader(ServiceRequestProof.REQUEST_ID, "applicability-request"); request.addHeader("traceparent", TRACE);
        var proof = new ServiceRequestProof.Request("roamly-product", "roamly-merchant", "GET", request.getRequestURI(), null,
                "applicability-request", TRACE, null, null, null, new byte[0]);
        request.addHeader(ServiceRequestProof.TOKEN, ServiceRequestProof.sign(Base64.getEncoder().encodeToString(keys.getPrivate().getEncoded()),
                "merchant-applicability-v1", proof, Clock.systemUTC()));
        return request;
    }
    private static KeyPair keys() {
        try { return KeyPairGenerator.getInstance("Ed25519").generateKeyPair(); }
        catch (Exception exception) { throw new IllegalStateException(exception); }
    }
}
