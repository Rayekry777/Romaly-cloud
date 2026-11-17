package com.roamly.discovery.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.roamly.infrastructure.security.ServiceRequestProof;
import feign.RequestTemplate;
import java.security.KeyPairGenerator;
import java.util.Base64;
import org.junit.jupiter.api.Test;

class MerchantDiscoveryReferenceConfigurationTest {
    private static final String TRACE =
            "00-12345678901234567890123456789012-1234567890123456-01";

    @Test
    void signsOnlyExactDiscoveryAuthorityReadsWithoutExternalContext() throws Exception {
        var pair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        String privateKey = Base64.getEncoder().encodeToString(pair.getPrivate().getEncoded());
        var interceptor = new MerchantDiscoveryReferenceConfiguration().discoveryReferenceBoundary(
                "roamly-discovery", "discovery-v1", privateKey);
        RequestTemplate template = template("/internal/v1/discovery/cities");

        interceptor.apply(template);

        assertEquals("roamly-discovery", template.headers().get(ServiceRequestProof.CALLER).iterator().next());
        assertNotNull(template.headers().get(ServiceRequestProof.TOKEN).iterator().next());

        RequestTemplate publicRoute = template("/v1/cities");
        assertThrows(IllegalStateException.class, () -> interceptor.apply(publicRoute));
        RequestTemplate bearer = template("/internal/v1/discovery/shop-types");
        bearer.header("Authorization", "Bearer external");
        assertThrows(IllegalStateException.class, () -> interceptor.apply(bearer));
    }

    @Test
    void locationRouteRequiresExactBoundedQuery() throws Exception {
        var pair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        String privateKey = Base64.getEncoder().encodeToString(pair.getPrivate().getEncoded());
        var interceptor = new MerchantDiscoveryReferenceConfiguration().discoveryReferenceBoundary(
                "roamly-discovery", "discovery-v1", privateKey);
        interceptor.apply(template(
                "/internal/v1/discovery/location-context?longitude=120.1&latitude=30.2"));
        assertThrows(IllegalStateException.class, () -> interceptor.apply(template(
                "/internal/v1/discovery/location-context?latitude=30.2&longitude=120.1")));
        assertThrows(IllegalStateException.class, () -> interceptor.apply(template(
                "/internal/v1/discovery/location-context?longitude=120.1&latitude=30.2&extra=1")));
    }

    @Test
    void bootstrapRouteRequiresCanonicalKeysetQuery() throws Exception {
        var pair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        String privateKey = Base64.getEncoder().encodeToString(pair.getPrivate().getEncoded());
        var interceptor = new MerchantDiscoveryReferenceConfiguration().discoveryReferenceBoundary(
                "roamly-discovery", "discovery-v1", privateKey);
        interceptor.apply(template("/internal/v1/discovery/bootstrap/shops?afterId=0&limit=200"));
        assertThrows(IllegalStateException.class, () -> interceptor.apply(template(
                "/internal/v1/discovery/bootstrap/shops?limit=200&afterId=0")));
    }

    private static RequestTemplate template(String url) {
        RequestTemplate template = new RequestTemplate();
        template.method("GET");
        template.uri(url);
        template.header(ServiceRequestProof.REQUEST_ID, "request-discovery");
        template.header("traceparent", TRACE);
        return template;
    }
}
