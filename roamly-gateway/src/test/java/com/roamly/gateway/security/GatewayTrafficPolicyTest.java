package com.roamly.gateway.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.net.InetSocketAddress;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.cloud.gateway.filter.ratelimit.RateLimiter;
import org.springframework.cloud.gateway.filter.ratelimit.RedisRateLimiter;
import org.springframework.http.HttpStatus;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import reactor.core.publisher.Mono;

class GatewayTrafficPolicyTest {

    @Test
    void allowedBearerUsesOnlyAHashAndContinuesTheRoute() {
        var limiter = mock(RedisRateLimiter.class);
        when(limiter.isAllowed(eq("route-a"), org.mockito.ArgumentMatchers.anyString()))
                .thenReturn(Mono.just(new RateLimiter.Response(true,
                        Map.of("X-RateLimit-Remaining", "4"))));
        var policy = new GatewayTrafficPolicy(limiter, true);
        var exchange = exchange("Bearer secret-token");
        var continued = new AtomicBoolean();

        policy.forRoute("route-a").filter(exchange, ignored -> {
            continued.set(true);
            return Mono.empty();
        }).block();

        assertTrue(continued.get());
        var key = ArgumentCaptor.forClass(String.class);
        verify(limiter).isAllowed(eq("route-a"), key.capture());
        assertTrue(key.getValue().matches("route-a:[0-9a-f]{64}"));
        assertFalse(key.getValue().contains("secret-token"));
        assertEquals("4", exchange.getResponse().getHeaders()
                .getFirst("X-RateLimit-Remaining"));
    }

    @Test
    void exhaustedBucketReturnsStable429WithoutCallingTheRoute() {
        var limiter = mock(RedisRateLimiter.class);
        when(limiter.isAllowed(eq("route-b"), org.mockito.ArgumentMatchers.anyString()))
                .thenReturn(Mono.just(new RateLimiter.Response(false, Map.of())));
        var policy = new GatewayTrafficPolicy(limiter, true);
        var exchange = exchange(null);
        var continued = new AtomicBoolean();

        policy.forRoute("route-b").filter(exchange, ignored -> {
            continued.set(true);
            return Mono.empty();
        }).block();

        assertFalse(continued.get());
        assertEquals(HttpStatus.TOO_MANY_REQUESTS, exchange.getResponse().getStatusCode());
        String body = exchange.getResponse().getBodyAsString().block();
        assertTrue(body.contains("GATEWAY_RATE_LIMITED"));
        assertTrue(body.contains("request-1"));
    }

    @Test
    void redisFailureClosesTheRouteWith503() {
        var limiter = mock(RedisRateLimiter.class);
        when(limiter.isAllowed(eq("route-c"), org.mockito.ArgumentMatchers.anyString()))
                .thenReturn(Mono.error(new IllegalStateException("redis unavailable")));
        var policy = new GatewayTrafficPolicy(limiter, true);
        var exchange = exchange(null);

        policy.forRoute("route-c").filter(exchange, ignored -> Mono.empty()).block();

        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, exchange.getResponse().getStatusCode());
        assertTrue(exchange.getResponse().getBodyAsString().block()
                .contains("GATEWAY_RATE_LIMIT_UNAVAILABLE"));
    }

    @Test
    void redisRateLimiterFailOpenSentinelIsConvertedTo503() {
        var limiter = mock(RedisRateLimiter.class);
        when(limiter.isAllowed(eq("route-sentinel"), org.mockito.ArgumentMatchers.anyString()))
                .thenReturn(Mono.just(new RateLimiter.Response(true,
                        Map.of(RedisRateLimiter.REMAINING_HEADER, "-1"))));
        var policy = new GatewayTrafficPolicy(limiter, true);
        var exchange = exchange(null);
        var continued = new AtomicBoolean();

        policy.forRoute("route-sentinel").filter(exchange, ignored -> {
            continued.set(true);
            return Mono.empty();
        }).block();

        assertFalse(continued.get());
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, exchange.getResponse().getStatusCode());
        assertTrue(exchange.getResponse().getBodyAsString().block()
                .contains("GATEWAY_RATE_LIMIT_UNAVAILABLE"));
    }

    @Test
    void downstreamFailureIsNotRewrittenAsARedisFailure() {
        var limiter = mock(RedisRateLimiter.class);
        when(limiter.isAllowed(eq("route-d"), org.mockito.ArgumentMatchers.anyString()))
                .thenReturn(Mono.just(new RateLimiter.Response(true, Map.of())));
        var policy = new GatewayTrafficPolicy(limiter, true);
        var exchange = exchange(null);

        var error = assertThrows(IllegalStateException.class,
                () -> policy.forRoute("route-d").filter(exchange,
                        ignored -> Mono.error(new IllegalStateException("downstream failed")))
                        .block());

        assertEquals("downstream failed", error.getMessage());
        assertTrue(exchange.getResponse().getStatusCode() == null);
    }

    @Test
    void routeAndSubjectDimensionsProduceIndependentOpaqueKeys() {
        var limiter = mock(RedisRateLimiter.class);
        var policy = new GatewayTrafficPolicy(limiter, true);
        var firstBearer = exchange("Bearer first-secret");
        var secondBearer = exchange("Bearer second-secret");
        var addressOnly = exchange(null);

        String firstRoute = policy.routeKey(firstBearer, "route-one");
        String secondRoute = policy.routeKey(firstBearer, "route-two");
        String secondSubject = policy.routeKey(secondBearer, "route-one");
        String addressSubject = policy.routeKey(addressOnly, "route-one");

        assertTrue(firstRoute.matches("route-one:[0-9a-f]{64}"));
        assertTrue(secondRoute.matches("route-two:[0-9a-f]{64}"));
        assertNotEquals(firstRoute, secondRoute);
        assertNotEquals(firstRoute, secondSubject);
        assertNotEquals(firstRoute, addressSubject);
        assertFalse(firstRoute.contains("first-secret"));
        assertFalse(secondSubject.contains("second-secret"));
        assertFalse(addressSubject.contains("192.0.2.4"));
    }

    private static MockServerWebExchange exchange(String authorization) {
        var builder = MockServerHttpRequest.get("/v1/cities")
                .remoteAddress(new InetSocketAddress("192.0.2.4", 12345))
                .header(ExternalBoundaryFilter.REQUEST_ID, "request-1");
        if (authorization != null) {
            builder.header("Authorization", authorization);
        }
        return MockServerWebExchange.from(builder.build());
    }
}
