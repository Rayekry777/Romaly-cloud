package com.roamly.platform.service;

import com.roamly.platform.repository.InternalRequestNonceRepository;
import com.roamly.platform.security.InternalMediaFilter;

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

class InternalProductMediaFilterTest {
    private static final String PATH =
            "/internal/v1/business-media/voucher-products/20/media/9/content";
    private static final String TRACE = "00-12345678901234567890123456789012-1234567890123456-01";

    @Test
    void acceptsOnlyDedicatedProductReadScope() throws Exception {
        KeyPair keys = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        InternalRequestNonceRepository nonces = mock(InternalRequestNonceRepository.class);
        when(nonces.claim(anyString(), anyString())).thenReturn(true);
        String publicKey = Base64.getEncoder().encodeToString(keys.getPublic().getEncoded());
        String trusted = "{\"product-media-v1\":{\"caller\":\"roamly-product\","
                + "\"publicKey\":\"" + publicKey + "\","
                + "\"scopes\":[\"platform.media.product-read\"]}}";
        var filter = new InternalMediaFilter(trusted, nonces);
        var request = request(keys, "product-media-v1");
        var response = new MockHttpServletResponse();
        filter.doFilter(request, response, (req, res) -> ((jakarta.servlet.http.HttpServletResponse) res)
                .setStatus(204));
        assertEquals(204, response.getStatus());

        String wrong = "{\"product-media-v1\":{\"caller\":\"roamly-product\","
                + "\"publicKey\":\"" + publicKey + "\","
                + "\"scopes\":[\"platform.media.post-read\"]}}";
        response = new MockHttpServletResponse();
        new InternalMediaFilter(wrong, nonces).doFilter(request(keys, "product-media-v1"), response,
                (req, res) -> ((jakarta.servlet.http.HttpServletResponse) res).setStatus(204));
        assertEquals(403, response.getStatus());
    }

    @Test
    void acceptsBodyBoundProductSummaryQueryWithTheSameReadScope() throws Exception {
        KeyPair keys = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        InternalRequestNonceRepository nonces = mock(InternalRequestNonceRepository.class);
        when(nonces.claim(anyString(), anyString())).thenReturn(true);
        String publicKey = Base64.getEncoder().encodeToString(keys.getPublic().getEncoded());
        String trusted = "{\"product-media-v1\":{\"caller\":\"roamly-product\","
                + "\"publicKey\":\"" + publicKey + "\","
                + "\"scopes\":[\"platform.media.product-read\"]}}";
        var filter = new InternalMediaFilter(trusted, nonces);
        String path = "/internal/v1/business-media/voucher-products/20/summaries";
        byte[] body = "{\"coverMediaId\":\"9\",\"detailMediaIds\":[]}".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        var request = new MockHttpServletRequest("POST", path);
        request.setContent(body);
        request.setContentType("application/json");
        request.addHeader(ServiceRequestProof.CALLER, "roamly-product");
        request.addHeader(ServiceRequestProof.REQUEST_ID, "request-product-summary");
        request.addHeader("traceparent", TRACE);
        var signed = new ServiceRequestProof.Request("roamly-platform", "roamly-product", "POST", path,
                null, "request-product-summary", TRACE, null, null, null, body);
        request.addHeader(ServiceRequestProof.TOKEN, ServiceRequestProof.sign(
                Base64.getEncoder().encodeToString(keys.getPrivate().getEncoded()),
                "product-media-v1", signed, Clock.systemUTC()));
        var response = new MockHttpServletResponse();

        filter.doFilter(request, response, (req, res) ->
                ((jakarta.servlet.http.HttpServletResponse) res).setStatus(204));

        assertEquals(204, response.getStatus());
    }

    @Test
    void requiresDedicatedProductWriteScopeForBindingCommands() throws Exception {
        KeyPair keys = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        InternalRequestNonceRepository nonces = mock(InternalRequestNonceRepository.class);
        when(nonces.claim(anyString(), anyString())).thenReturn(true);
        String publicKey = Base64.getEncoder().encodeToString(keys.getPublic().getEncoded());
        String trusted = "{\"product-media-v2\":{\"caller\":\"roamly-product\","
                + "\"publicKey\":\"" + publicKey + "\","
                + "\"scopes\":[\"platform.media.product-write\"]}}";
        var filter = new InternalMediaFilter(trusted, nonces);
        byte[] body = "{\"productId\":\"20\",\"merchantAccountId\":\"7\",\"detailMediaIds\":[],\"operationId\":\"op-12345678\"}"
                .getBytes(java.nio.charset.StandardCharsets.UTF_8);
        String key = "prepare-12345678";
        var request = command(keys, "product-media-v2", InternalMediaFilter.VOUCHER_PREPARE_PATH, key, body);
        var response = new MockHttpServletResponse();
        filter.doFilter(request, response, (req, res) ->
                ((jakarta.servlet.http.HttpServletResponse) res).setStatus(204));
        assertEquals(204, response.getStatus());

        String readOnly = "{\"product-media-v1\":{\"caller\":\"roamly-product\","
                + "\"publicKey\":\"" + publicKey + "\","
                + "\"scopes\":[\"platform.media.product-read\"]}}";
        response = new MockHttpServletResponse();
        new InternalMediaFilter(readOnly, nonces).doFilter(
                command(keys, "product-media-v1", InternalMediaFilter.VOUCHER_PREPARE_PATH, key, body),
                response, (req, res) -> ((jakarta.servlet.http.HttpServletResponse) res).setStatus(204));
        assertEquals(403, response.getStatus());
    }

    private MockHttpServletRequest command(KeyPair keys, String keyId, String path, String idempotencyKey,
            byte[] body) {
        var request = new MockHttpServletRequest("POST", path);
        request.setContent(body);
        request.setContentType("application/json");
        request.addHeader(ServiceRequestProof.CALLER, "roamly-product");
        request.addHeader(ServiceRequestProof.REQUEST_ID, "request-product-binding");
        request.addHeader("traceparent", TRACE);
        request.addHeader("Idempotency-Key", idempotencyKey);
        var signed = new ServiceRequestProof.Request("roamly-platform", "roamly-product", "POST", path,
                null, "request-product-binding", TRACE, null, null, idempotencyKey, body);
        request.addHeader(ServiceRequestProof.TOKEN, ServiceRequestProof.sign(
                Base64.getEncoder().encodeToString(keys.getPrivate().getEncoded()), keyId, signed,
                Clock.systemUTC()));
        return request;
    }

    private MockHttpServletRequest request(KeyPair keys, String keyId) {
        var request = new MockHttpServletRequest("GET", PATH);
        request.addHeader(ServiceRequestProof.CALLER, "roamly-product");
        request.addHeader(ServiceRequestProof.REQUEST_ID, "request-product-media");
        request.addHeader("traceparent", TRACE);
        var signed = new ServiceRequestProof.Request("roamly-platform", "roamly-product", "GET", PATH,
                null, "request-product-media", TRACE, null, null, null, new byte[0]);
        request.addHeader(ServiceRequestProof.TOKEN, ServiceRequestProof.sign(
                Base64.getEncoder().encodeToString(keys.getPrivate().getEncoded()),
                keyId, signed, Clock.systemUTC()));
        return request;
    }
}
