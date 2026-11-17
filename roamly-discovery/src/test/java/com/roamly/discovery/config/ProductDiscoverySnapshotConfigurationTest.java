package com.roamly.discovery.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.roamly.infrastructure.security.ServiceRequestProof;
import feign.RequestTemplate;
import java.security.KeyPairGenerator;
import java.util.Base64;
import org.junit.jupiter.api.Test;

class ProductDiscoverySnapshotConfigurationTest {
    @Test
    void signsOnlyCanonicalProductSnapshotRequest() throws Exception {
        var keys = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        String privateKey = Base64.getEncoder().encodeToString(keys.getPrivate().getEncoded());
        var signer = new ProductDiscoverySnapshotConfiguration().productDiscoverySigner(
                "roamly-discovery", "discovery-v1", privateKey);
        RequestTemplate valid = template("/internal/v1/discovery/bootstrap/products?afterId=0&limit=200");
        signer.apply(valid);
        assertEquals("roamly-discovery",
                valid.headers().get(ServiceRequestProof.CALLER).iterator().next());
        assertNotNull(valid.headers().get(ServiceRequestProof.TOKEN).iterator().next());
        assertThrows(IllegalArgumentException.class, () -> signer.apply(template(
                "/internal/v1/discovery/bootstrap/products?limit=200&afterId=0")));
    }

    private static RequestTemplate template(String url) {
        RequestTemplate template = new RequestTemplate();
        template.method("GET");
        template.uri(url);
        template.header(ServiceRequestProof.REQUEST_ID, "discovery-request");
        template.header("traceparent",
                "00-12345678901234567890123456789012-1234567890123456-01");
        return template;
    }
}
