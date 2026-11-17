package com.roamly.clients.platform;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.roamly.infrastructure.security.ServiceRequestProof;
import feign.RequestInterceptor;
import feign.RequestTemplate;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.time.Clock;
import java.util.Base64;
import org.junit.jupiter.api.Test;

class SupportMediaClientConfigurationTest {
    private static final String TRACE =
            "00-12345678901234567890123456789012-1234567890123456-01";

    @Test
    void signsOnlyFixedSupportMediaOperationsWithTheirIdempotencyPolicy() throws Exception {
        KeyPair keys = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        RequestInterceptor interceptor = new SupportMediaClientConfiguration().supportMediaSigner(
                "roamly-support", "support-media-v1",
                Base64.getEncoder().encodeToString(keys.getPrivate().getEncoded()));
        RequestTemplate upload = template(SupportMediaClientConfiguration.UPLOAD_PATH, "upload-12345678");
        RequestTemplate content = template(SupportMediaClientConfiguration.CONTENT_PATH, null);
        RequestTemplate deletion = template(SupportMediaClientConfiguration.DELETE_PATH, "delete-12345678");

        interceptor.apply(upload);
        interceptor.apply(content);
        interceptor.apply(deletion);

        verify(upload, keys, "upload-12345678");
        verify(content, keys, null);
        verify(deletion, keys, "delete-12345678");
        assertThrows(IllegalArgumentException.class,
                () -> interceptor.apply(template("/internal/v1/business-media/application-bindings", "bad-12345678")));
        assertThrows(IllegalArgumentException.class,
                () -> interceptor.apply(template(SupportMediaClientConfiguration.UPLOAD_PATH, null)));
        assertThrows(IllegalArgumentException.class,
                () -> interceptor.apply(template(SupportMediaClientConfiguration.CONTENT_PATH, "extra-12345678")));
    }

    @Test
    void rejectsExternalAuthorizationAndTransactionContext() throws Exception {
        KeyPair keys = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        RequestInterceptor interceptor = new SupportMediaClientConfiguration().supportMediaSigner(
                "roamly-support", "support-media-v1",
                Base64.getEncoder().encodeToString(keys.getPrivate().getEncoded()));
        RequestTemplate external = template(SupportMediaClientConfiguration.CONTENT_PATH, null);
        external.header("Authorization", "Bearer external");
        RequestTemplate transaction = template(SupportMediaClientConfiguration.CONTENT_PATH, null);
        transaction.header("TX_XID", "global-transaction");

        assertThrows(IllegalArgumentException.class, () -> interceptor.apply(external));
        assertThrows(IllegalArgumentException.class, () -> interceptor.apply(transaction));
    }

    private RequestTemplate template(String path, String idempotencyKey) {
        var template = new RequestTemplate();
        template.method("POST");
        template.uri(path);
        template.header(ServiceRequestProof.REQUEST_ID, "request-support-media");
        template.header("traceparent", TRACE);
        if (idempotencyKey != null) template.header("Idempotency-Key", idempotencyKey);
        template.body("{\"objectKey\":\"customer-service/71/19.png\"}"
                .getBytes(StandardCharsets.UTF_8), StandardCharsets.UTF_8);
        return template;
    }

    private void verify(RequestTemplate template, KeyPair keys, String idempotencyKey) {
        String path = java.net.URI.create(template.url()).getRawPath();
        String token = template.headers().get(ServiceRequestProof.TOKEN).iterator().next();
        assertNotNull(ServiceRequestProof.verify(token, keys.getPublic(),
                new ServiceRequestProof.Request("roamly-platform", "roamly-support", "POST", path,
                        null, "request-support-media", TRACE, null, null, idempotencyKey,
                        template.body()), Clock.systemUTC()));
    }
}
