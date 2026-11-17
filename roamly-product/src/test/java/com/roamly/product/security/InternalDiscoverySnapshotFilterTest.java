package com.roamly.product.security;

import com.roamly.product.repository.ProductInternalRequestNonceRepository;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.roamly.infrastructure.security.ServiceRequestProof;
import java.security.KeyPairGenerator;
import java.time.Clock;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import tools.jackson.databind.json.JsonMapper;

class InternalDiscoverySnapshotFilterTest {
    @Test
    void acceptsExactDiscoveryScopeAndRejectsQueryShapeChanges() throws Exception {
        var keys = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        String privateKey = Base64.getEncoder().encodeToString(keys.getPrivate().getEncoded());
        String config = JsonMapper.builder().build().writeValueAsString(Map.of("discovery-v1", Map.of(
                "caller", "roamly-discovery",
                "publicKey", Base64.getEncoder().encodeToString(keys.getPublic().getEncoded()),
                "scopes", List.of(InternalDiscoverySnapshotFilter.SCOPE))));
        var nonces = mock(ProductInternalRequestNonceRepository.class);
        when(nonces.claim(org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString())).thenReturn(true);
        var filter = new InternalDiscoverySnapshotFilter(config, nonces);

        var accepted = new MockHttpServletResponse();
        filter.doFilter(request("afterId=0&limit=200", privateKey, "request-1"), accepted,
                (req, res) -> ((MockHttpServletResponse) res).setStatus(204));
        assertEquals(204, accepted.getStatus());

        var denied = new MockHttpServletResponse();
        filter.doFilter(request("limit=200&afterId=0", privateKey, "request-2"), denied,
                (req, res) -> {});
        assertEquals(403, denied.getStatus());
        assertTrue(denied.getContentAsString().contains("SERVICE_SCOPE_DENIED"));
    }

    private static MockHttpServletRequest request(String query, String privateKey, String requestId) {
        String trace = "00-12345678901234567890123456789012-1234567890123456-01";
        var signed = new ServiceRequestProof.Request("roamly-product", "roamly-discovery", "GET",
                InternalDiscoverySnapshotFilter.PATH, query, requestId, trace, null, null, null, null);
        var request = new MockHttpServletRequest("GET", InternalDiscoverySnapshotFilter.PATH);
        request.setQueryString(query);
        request.addHeader(ServiceRequestProof.CALLER, "roamly-discovery");
        request.addHeader(ServiceRequestProof.REQUEST_ID, requestId);
        request.addHeader("traceparent", trace);
        request.addHeader(ServiceRequestProof.TOKEN,
                ServiceRequestProof.sign(privateKey, "discovery-v1", signed, Clock.systemUTC()));
        return request;
    }
}
