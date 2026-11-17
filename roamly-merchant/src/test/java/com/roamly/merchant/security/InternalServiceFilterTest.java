package com.roamly.merchant.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.roamly.infrastructure.security.ServiceRequestProof;
import java.security.KeyPairGenerator;
import java.time.Clock;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import tools.jackson.databind.json.JsonMapper;

class InternalServiceFilterTest {
    @SuppressWarnings("unchecked")
    @Test
    void validatesSignedMerchantScopeAndRejectsReplay() throws Exception {
        var pair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        String config = JsonMapper.builder().build().writeValueAsString(Map.of("platform-v1", Map.of(
                "caller", "roamly-platform",
                "publicKey", Base64.getEncoder().encodeToString(pair.getPublic().getEncoded()),
                "scopes", List.of("merchant.session.verify"))));
        var redis = mock(StringRedisTemplate.class);
        ValueOperations<String, String> values = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(values);
        when(values.setIfAbsent(anyString(), eq("1"), any(Duration.class))).thenReturn(true, false);
        var filter = new InternalServiceFilter(config, redis);
        String path = "/internal/v1/merchants/session";
        String trace = "00-12345678901234567890123456789012-1234567890123456-01";
        String authorization = "Bearer merchant-token";
        String privateKey = Base64.getEncoder().encodeToString(pair.getPrivate().getEncoded());
        var proofRequest = new ServiceRequestProof.Request(
                "roamly-merchant", "roamly-platform", "GET", path, null, "request-1", trace,
                authorization, null, null, null);
        String proof = ServiceRequestProof.sign(privateKey, "platform-v1", proofRequest, Clock.systemUTC());

        MockHttpServletRequest request = request(path, trace, authorization, proof);
        var response = new MockHttpServletResponse();
        filter.doFilter(request, response, (req, res) -> ((MockHttpServletResponse) res).setStatus(204));
        assertEquals(204, response.getStatus());
        assertEquals("request-1", response.getHeader(ServiceRequestProof.REQUEST_ID));

        var replay = new MockHttpServletResponse();
        filter.doFilter(request(path, trace, authorization, proof), replay, (req, res) -> {});
        assertEquals(401, replay.getStatus());
        assertTrue(replay.getContentAsString().contains("SERVICE_REQUEST_REPLAYED"));
    }

    @SuppressWarnings("unchecked")
    @Test
    void rejectsWhenReplayStoreIsUnavailable() throws Exception {
        var pair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        String config = JsonMapper.builder().build().writeValueAsString(Map.of("platform-v1", Map.of(
                "caller", "roamly-platform",
                "publicKey", Base64.getEncoder().encodeToString(pair.getPublic().getEncoded()),
                "scopes", List.of("merchant.session.verify"))));
        var redis = mock(StringRedisTemplate.class);
        ValueOperations<String, String> values = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(values);
        when(values.setIfAbsent(anyString(), eq("1"), any(Duration.class)))
                .thenThrow(new RedisConnectionFailureException("unavailable"));
        var filter = new InternalServiceFilter(config, redis);
        String path = "/internal/v1/merchants/session";
        String trace = "00-12345678901234567890123456789012-1234567890123456-01";
        String authorization = "Bearer merchant-token";
        String privateKey = Base64.getEncoder().encodeToString(pair.getPrivate().getEncoded());
        var proofRequest = new ServiceRequestProof.Request(
                "roamly-merchant", "roamly-platform", "GET", path, null, "request-1", trace,
                authorization, null, null, null);
        String proof = ServiceRequestProof.sign(privateKey, "platform-v1", proofRequest, Clock.systemUTC());

        var response = new MockHttpServletResponse();
        filter.doFilter(request(path, trace, authorization, proof), response, (req, res) -> {});

        assertEquals(503, response.getStatus());
        assertTrue(response.getContentAsString().contains("SERVICE_IDENTITY_UNAVAILABLE"));
    }

    @SuppressWarnings("unchecked")
    @Test
    void acceptsDedicatedShopContentScopeWithoutExternalContext() throws Exception {
        var pair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        String config = JsonMapper.builder().build().writeValueAsString(Map.of("content-shop-v1", Map.of(
                "caller", "roamly-content",
                "publicKey", Base64.getEncoder().encodeToString(pair.getPublic().getEncoded()),
                "scopes", List.of("merchant.shop.content-read"))));
        var redis = mock(StringRedisTemplate.class);
        ValueOperations<String, String> values = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(values);
        when(values.setIfAbsent(anyString(), eq("1"), any(Duration.class))).thenReturn(true);
        var filter = new InternalServiceFilter(config, redis);
        String path = "/internal/v1/shops/9/content-summary";
        String trace = "00-22345678901234567890123456789012-2234567890123456-01";
        String privateKey = Base64.getEncoder().encodeToString(pair.getPrivate().getEncoded());
        var signed = new ServiceRequestProof.Request(
                "roamly-merchant", "roamly-content", "GET", path, null, "request-shop", trace,
                null, null, null, null);
        String proof = ServiceRequestProof.sign(privateKey, "content-shop-v1", signed, Clock.systemUTC());
        var request = new MockHttpServletRequest("GET", path);
        request.addHeader(ServiceRequestProof.CALLER, "roamly-content");
        request.addHeader(ServiceRequestProof.REQUEST_ID, "request-shop");
        request.addHeader(ServiceRequestProof.TOKEN, proof);
        request.addHeader("traceparent", trace);
        var response = new MockHttpServletResponse();

        filter.doFilter(request, response, (req, res) -> ((MockHttpServletResponse) res).setStatus(204));

        assertEquals(204, response.getStatus());

        var externalContext = new ServiceRequestProof.Request(
                "roamly-merchant", "roamly-content", "GET", path, null, "request-shop-bearer", trace,
                "Bearer external-user", null, null, null);
        String externalProof = ServiceRequestProof.sign(
                privateKey, "content-shop-v1", externalContext, Clock.systemUTC());
        var externalRequest = new MockHttpServletRequest("GET", path);
        externalRequest.addHeader(ServiceRequestProof.CALLER, "roamly-content");
        externalRequest.addHeader(ServiceRequestProof.REQUEST_ID, "request-shop-bearer");
        externalRequest.addHeader(ServiceRequestProof.TOKEN, externalProof);
        externalRequest.addHeader("traceparent", trace);
        externalRequest.addHeader("Authorization", "Bearer external-user");
        var externalResponse = new MockHttpServletResponse();

        filter.doFilter(externalRequest, externalResponse, (req, res) -> {});

        assertEquals(403, externalResponse.getStatus());
        assertTrue(externalResponse.getContentAsString().contains("SERVICE_SCOPE_DENIED"));
    }

    @SuppressWarnings("unchecked")
    @Test
    void acceptsShopAvailabilityWithDedicatedContentScope() throws Exception {
        var pair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        String config = JsonMapper.builder().build().writeValueAsString(Map.of("content-shop-v3", Map.of(
                "caller", "roamly-content",
                "publicKey", Base64.getEncoder().encodeToString(pair.getPublic().getEncoded()),
                "scopes", List.of("merchant.shop.content-read"))));
        var redis = mock(StringRedisTemplate.class);
        ValueOperations<String, String> values = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(values);
        when(values.setIfAbsent(anyString(), eq("1"), any(Duration.class))).thenReturn(true);
        var filter = new InternalServiceFilter(config, redis);
        String path = "/internal/v1/shops/9/content-availability";
        String trace = "00-52345678901234567890123456789012-5234567890123456-01";
        String privateKey = Base64.getEncoder().encodeToString(pair.getPrivate().getEncoded());
        var signed = new ServiceRequestProof.Request(
                "roamly-merchant", "roamly-content", "GET", path, null, "request-shop-list", trace,
                null, null, null, null);
        String proof = ServiceRequestProof.sign(privateKey, "content-shop-v3", signed, Clock.systemUTC());
        var request = new MockHttpServletRequest("GET", path);
        request.addHeader(ServiceRequestProof.CALLER, "roamly-content");
        request.addHeader(ServiceRequestProof.REQUEST_ID, "request-shop-list");
        request.addHeader(ServiceRequestProof.TOKEN, proof);
        request.addHeader("traceparent", trace);
        var response = new MockHttpServletResponse();

        filter.doFilter(request, response, (req, res) -> ((MockHttpServletResponse) res).setStatus(204));

        assertEquals(204, response.getStatus());
    }

    @SuppressWarnings("unchecked")
    @Test
    void acceptsOnlyDedicatedProductShopScope() throws Exception {
        var pair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        String config = JsonMapper.builder().build().writeValueAsString(Map.of("product-shop-v1", Map.of(
                "caller", "roamly-product",
                "publicKey", Base64.getEncoder().encodeToString(pair.getPublic().getEncoded()),
                "scopes", List.of("merchant.shop.product-read"))));
        var redis = mock(StringRedisTemplate.class);
        ValueOperations<String, String> values = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(values);
        when(values.setIfAbsent(anyString(), eq("1"), any(Duration.class))).thenReturn(true);
        var filter = new InternalServiceFilter(config, redis);
        String path = "/internal/v1/shops/9/product-snapshot";
        String trace = "00-62345678901234567890123456789012-6234567890123456-01";
        String privateKey = Base64.getEncoder().encodeToString(pair.getPrivate().getEncoded());
        var signed = new ServiceRequestProof.Request(
                "roamly-merchant", "roamly-product", "GET", path, null, "request-product-shop", trace,
                null, null, null, null);
        String proof = ServiceRequestProof.sign(privateKey, "product-shop-v1", signed, Clock.systemUTC());
        var request = new MockHttpServletRequest("GET", path);
        request.addHeader(ServiceRequestProof.CALLER, "roamly-product");
        request.addHeader(ServiceRequestProof.REQUEST_ID, "request-product-shop");
        request.addHeader(ServiceRequestProof.TOKEN, proof);
        request.addHeader("traceparent", trace);
        var response = new MockHttpServletResponse();

        filter.doFilter(request, response, (req, res) -> ((MockHttpServletResponse) res).setStatus(204));

        assertEquals(204, response.getStatus());
    }

    @SuppressWarnings("unchecked")
    @Test
    void acceptsOnlyTradeCallerWithDedicatedShopTradeScope() throws Exception {
        var pair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        String config = JsonMapper.builder().build().writeValueAsString(Map.of("trade-shop-v1", Map.of(
                "caller", "roamly-trade",
                "publicKey", Base64.getEncoder().encodeToString(pair.getPublic().getEncoded()),
                "scopes", List.of("merchant.shop.trade-read"))));
        var redis = mock(StringRedisTemplate.class);
        ValueOperations<String, String> values = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(values);
        when(values.setIfAbsent(anyString(), eq("1"), any(Duration.class))).thenReturn(true);
        var filter = new InternalServiceFilter(config, redis);
        String path = "/internal/v1/shops/9/trade-availability";
        String trace = "00-72345678901234567890123456789012-7234567890123456-01";
        String privateKey = Base64.getEncoder().encodeToString(pair.getPrivate().getEncoded());
        var signed = new ServiceRequestProof.Request(
                "roamly-merchant", "roamly-trade", "GET", path, null, "request-trade-shop", trace,
                null, null, null, null);
        String proof = ServiceRequestProof.sign(privateKey, "trade-shop-v1", signed, Clock.systemUTC());
        var request = new MockHttpServletRequest("GET", path);
        request.addHeader(ServiceRequestProof.CALLER, "roamly-trade");
        request.addHeader(ServiceRequestProof.REQUEST_ID, "request-trade-shop");
        request.addHeader(ServiceRequestProof.TOKEN, proof);
        request.addHeader("traceparent", trace);
        var response = new MockHttpServletResponse();

        filter.doFilter(request, response, (req, res) -> ((MockHttpServletResponse) res).setStatus(204));

        assertEquals(204, response.getStatus());
    }

    @SuppressWarnings("unchecked")
    @Test
    void acceptsSignedProductReviewBatchQueryWithoutExternalContext() throws Exception {
        var pair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        String config = JsonMapper.builder().build().writeValueAsString(Map.of("product-shop-v1", Map.of(
                "caller", "roamly-product",
                "publicKey", Base64.getEncoder().encodeToString(pair.getPublic().getEncoded()),
                "scopes", List.of("merchant.shop.product-read"))));
        var redis = mock(StringRedisTemplate.class);
        ValueOperations<String, String> values = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(values);
        when(values.setIfAbsent(anyString(), eq("1"), any(Duration.class))).thenReturn(true);
        var filter = new InternalServiceFilter(config, redis);
        String path = "/internal/v1/shops/product-review-snapshots";
        String query = "shopIds=9%2C10";
        String trace = "00-82345678901234567890123456789012-8234567890123456-01";
        String privateKey = Base64.getEncoder().encodeToString(pair.getPrivate().getEncoded());
        var signed = new ServiceRequestProof.Request(
                "roamly-merchant", "roamly-product", "GET", path, query,
                "request-product-review", trace, null, null, null, null);
        String proof = ServiceRequestProof.sign(
                privateKey, "product-shop-v1", signed, Clock.systemUTC());
        var request = new MockHttpServletRequest("GET", path);
        request.setQueryString(query);
        request.addHeader(ServiceRequestProof.CALLER, "roamly-product");
        request.addHeader(ServiceRequestProof.REQUEST_ID, "request-product-review");
        request.addHeader(ServiceRequestProof.TOKEN, proof);
        request.addHeader("traceparent", trace);
        var response = new MockHttpServletResponse();

        filter.doFilter(request, response,
                (req, res) -> ((MockHttpServletResponse) res).setStatus(204));

        assertEquals(204, response.getStatus());
    }

    @SuppressWarnings("unchecked")
    @Test
    void requiresDedicatedCityContentScope() throws Exception {
        var pair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        String config = JsonMapper.builder().build().writeValueAsString(Map.of("content-shop-v3", Map.of(
                "caller", "roamly-content",
                "publicKey", Base64.getEncoder().encodeToString(pair.getPublic().getEncoded()),
                "scopes", List.of("merchant.city.content-read"))));
        var redis = mock(StringRedisTemplate.class);
        ValueOperations<String, String> values = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(values);
        when(values.setIfAbsent(anyString(), eq("1"), any(Duration.class))).thenReturn(true);
        var filter = new InternalServiceFilter(config, redis);
        String path = "/internal/v1/cities/310100/content-availability";
        String trace = "00-32345678901234567890123456789012-3234567890123456-01";
        String privateKey = Base64.getEncoder().encodeToString(pair.getPrivate().getEncoded());
        var signed = new ServiceRequestProof.Request(
                "roamly-merchant", "roamly-content", "GET", path, null, "request-city", trace,
                null, null, null, null);
        String proof = ServiceRequestProof.sign(privateKey, "content-shop-v3", signed, Clock.systemUTC());
        var request = new MockHttpServletRequest("GET", path);
        request.addHeader(ServiceRequestProof.CALLER, "roamly-content");
        request.addHeader(ServiceRequestProof.REQUEST_ID, "request-city");
        request.addHeader(ServiceRequestProof.TOKEN, proof);
        request.addHeader("traceparent", trace);
        var response = new MockHttpServletResponse();

        filter.doFilter(request, response, (req, res) -> ((MockHttpServletResponse) res).setStatus(204));

        assertEquals(204, response.getStatus());
    }

    @SuppressWarnings("unchecked")
    @Test
    void orderReaderRequiresTradeScopeAndBoundContextAndRejectsReplay() throws Exception {
        var pair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        String privateKey = Base64.getEncoder().encodeToString(pair.getPrivate().getEncoded());
        String trace = "00-12345678901234567890123456789012-1234567890123456-01";
        for (String path : List.of(InternalServiceFilter.ORDER_READER_PATH, InternalServiceFilter.REDEMPTION_READER_PATH))
        for (String variant : List.of("valid","other-caller","wrong-scope","query","xid","key","no-bearer")) {
            String caller = variant.equals("other-caller") ? "roamly-platform" : "roamly-trade";
            String scope = variant.equals("wrong-scope") ? "merchant.shop.trade-read" : "merchant.session.verify";
            String config = JsonMapper.builder().build().writeValueAsString(Map.of("order-v1",Map.of(
                    "caller",caller,"publicKey",Base64.getEncoder().encodeToString(pair.getPublic().getEncoded()),"scopes",List.of(scope))));
            var redis = mock(StringRedisTemplate.class);
            ValueOperations<String,String> values = mock(ValueOperations.class);
            when(redis.opsForValue()).thenReturn(values);
            when(values.setIfAbsent(anyString(),eq("1"),any(Duration.class))).thenReturn(true,false);
            var filter = new InternalServiceFilter(config,redis);
            String authorization = variant.equals("no-bearer") ? null : "Bearer test-order-reader";
            String query = variant.equals("query") ? "shopId=9" : null;
            String xid = variant.equals("xid") ? "test:1:1" : null;
            String key = variant.equals("key") ? "test-key" : null;
            var signed = new ServiceRequestProof.Request("roamly-merchant",caller,"GET",path,query,"order-reader-test",trace,authorization,xid,key,null);
            String proof = ServiceRequestProof.sign(privateKey,"order-v1",signed,Clock.systemUTC());
            var request = new MockHttpServletRequest("GET",path);
            request.setQueryString(query);
            request.addHeader(ServiceRequestProof.CALLER,caller);
            request.addHeader(ServiceRequestProof.TOKEN,proof);
            request.addHeader(ServiceRequestProof.REQUEST_ID,"order-reader-test");
            request.addHeader("traceparent",trace);
            if (authorization != null) request.addHeader("Authorization",authorization);
            if (xid != null) request.addHeader("TX_XID",xid);
            if (key != null) request.addHeader("Idempotency-Key",key);
            var response = new MockHttpServletResponse();
            filter.doFilter(request,response,(req,res) -> ((MockHttpServletResponse) res).setStatus(204));
            assertEquals(variant.equals("valid") ? 204 : 403,response.getStatus(),variant);
            if (variant.equals("valid")) {
                var replay = new MockHttpServletResponse();
                filter.doFilter(request,replay,(req,res) -> {});
                assertEquals(401,replay.getStatus());
                assertTrue(replay.getContentAsString().contains("SERVICE_REQUEST_REPLAYED"));
            }
        }
    }

    private MockHttpServletRequest request(String path, String trace, String authorization, String proof) {
        var request = new MockHttpServletRequest("GET", path);
        request.addHeader(ServiceRequestProof.CALLER, "roamly-platform");
        request.addHeader(ServiceRequestProof.REQUEST_ID, "request-1");
        request.addHeader(ServiceRequestProof.TOKEN, proof);
        request.addHeader("traceparent", trace);
        request.addHeader("Authorization", authorization);
        return request;
    }
}
