package com.roamly.platform.security;

import com.roamly.platform.repository.InternalRequestNonceRepository;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.roamly.infrastructure.security.ServiceRequestProof;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.time.Clock;
import java.util.Base64;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class InternalSupportMediaFilterTest {
    private static final String TRACE =
            "00-12345678901234567890123456789012-1234567890123456-01";

    @Test
    void acceptsLargeBodyOnlyWithDedicatedScopeAndCommandKey() throws Exception {
        KeyPair keys = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        var nonces = mock(InternalRequestNonceRepository.class);
        when(nonces.claim(anyString(), anyString())).thenReturn(true);
        byte[] body = ("{\"contentBase64\":\"" + "A".repeat(20_000) + "\"}")
                .getBytes(java.nio.charset.StandardCharsets.UTF_8);
        var response = invoke(filter(keys, nonces, "platform.media.support"),
                request(keys, InternalMediaFilter.SUPPORT_UPLOAD_PATH, body, "upload-12345678"));
        assertEquals(204, response.getStatus());

        response = invoke(filter(keys, nonces, "platform.media.post-write"),
                request(keys, InternalMediaFilter.SUPPORT_UPLOAD_PATH, body, "upload-12345678"));
        assertEquals(403, response.getStatus());
        response = invoke(filter(keys, nonces, "platform.media.support"),
                request(keys, InternalMediaFilter.SUPPORT_UPLOAD_PATH, body, null));
        assertEquals(400, response.getStatus());
    }

    @Test
    void acceptsBodyBoundContentReadWithoutIdempotencyKey() throws Exception {
        KeyPair keys = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        var nonces = mock(InternalRequestNonceRepository.class);
        when(nonces.claim(anyString(), anyString())).thenReturn(true);
        byte[] body = "{\"objectKey\":\"customer-service/71/19.png\"}"
                .getBytes(java.nio.charset.StandardCharsets.UTF_8);

        var response = invoke(filter(keys, nonces, "platform.media.support"),
                request(keys, InternalMediaFilter.SUPPORT_CONTENT_PATH, body, null));

        assertEquals(204, response.getStatus());
    }

    private InternalMediaFilter filter(KeyPair keys, InternalRequestNonceRepository nonces, String scope) {
        String trusted = "{\"support-media-v1\":{\"caller\":\"roamly-support\","
                + "\"publicKey\":\"" + Base64.getEncoder().encodeToString(keys.getPublic().getEncoded()) + "\","
                + "\"scopes\":[\"" + scope + "\"]}}";
        return new InternalMediaFilter(trusted, nonces);
    }

    private MockHttpServletRequest request(
            KeyPair keys, String path, byte[] body, String idempotencyKey) {
        var request = new MockHttpServletRequest("POST", path);
        request.setContent(body);
        request.setContentType("application/json");
        request.addHeader(ServiceRequestProof.CALLER, "roamly-support");
        request.addHeader(ServiceRequestProof.REQUEST_ID, "request-support-media");
        request.addHeader("traceparent", TRACE);
        if (idempotencyKey != null) request.addHeader("Idempotency-Key", idempotencyKey);
        var signed = new ServiceRequestProof.Request("roamly-platform", "roamly-support", "POST", path,
                null, "request-support-media", TRACE, null, null, idempotencyKey, body);
        request.addHeader(ServiceRequestProof.TOKEN, ServiceRequestProof.sign(
                Base64.getEncoder().encodeToString(keys.getPrivate().getEncoded()),
                "support-media-v1", signed, Clock.systemUTC()));
        return request;
    }

    private MockHttpServletResponse invoke(InternalMediaFilter filter, MockHttpServletRequest request)
            throws Exception {
        var response = new MockHttpServletResponse();
        filter.doFilter(request, response, (req, res) ->
                ((jakarta.servlet.http.HttpServletResponse) res).setStatus(204));
        return response;
    }
}
