package com.roamly.gateway.security;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cloud.gateway.filter.GatewayFilter;
import org.springframework.cloud.gateway.filter.ratelimit.RedisRateLimiter;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

/** Enforces route-scoped Redis token buckets without storing raw bearer tokens. */
@Component
public class GatewayTrafficPolicy {
    private final RedisRateLimiter rateLimiter;
    private final boolean enabled;

    public GatewayTrafficPolicy(RedisRateLimiter rateLimiter,
            @Value("${ray.gateway.rate-limit.enabled:false}") boolean enabled) {
        this.rateLimiter = rateLimiter;
        this.enabled = enabled;
    }

    /** Returns the rate-limit filter bound to one reviewed route identifier. */
    public GatewayFilter forRoute(String routeId) {
        return (exchange, chain) -> {
            if (!enabled) {
                return chain.filter(exchange);
            }
            String key = routeKey(exchange, routeId);
            return rateLimiter.isAllowed(routeId, key)
                    .materialize()
                    .flatMap(signal -> {
                        if (signal.isOnError() || !signal.hasValue()) {
                            return reject(exchange, HttpStatus.SERVICE_UNAVAILABLE,
                                    "GATEWAY_RATE_LIMIT_UNAVAILABLE", "限流服务暂不可用");
                        }
                        var result = signal.get();
                        if ("-1".equals(result.getHeaders().get(
                                RedisRateLimiter.REMAINING_HEADER))) {
                            return reject(exchange, HttpStatus.SERVICE_UNAVAILABLE,
                                    "GATEWAY_RATE_LIMIT_UNAVAILABLE", "限流服务暂不可用");
                        }
                        result.getHeaders().forEach(exchange.getResponse().getHeaders()::set);
                        if (result.isAllowed()) {
                            return chain.filter(exchange);
                        }
                        return reject(exchange, HttpStatus.TOO_MANY_REQUESTS,
                                "GATEWAY_RATE_LIMITED", "请求过于频繁");
                    });
        };
    }

    String routeKey(ServerWebExchange exchange, String routeId) {
        String authorization = exchange.getRequest().getHeaders().getFirst(HttpHeaders.AUTHORIZATION);
        String subject;
        if (authorization != null && !authorization.isBlank()) {
            subject = "authorization:" + authorization;
        } else {
            InetSocketAddress remote = exchange.getRequest().getRemoteAddress();
            String address = remote == null || remote.getAddress() == null
                    ? "unknown" : remote.getAddress().getHostAddress();
            subject = "address:" + address;
        }
        return routeId + ":" + sha256(subject);
    }

    private static String sha256(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException("SHA-256 is required by the JVM", error);
        }
    }

    private static Mono<Void> reject(ServerWebExchange exchange, HttpStatus status,
            String code, String message) {
        if (exchange.getResponse().isCommitted()) {
            return Mono.empty();
        }
        String requestId = exchange.getResponse().getHeaders()
                .getFirst(ExternalBoundaryFilter.REQUEST_ID);
        if (requestId == null) {
            requestId = exchange.getRequest().getHeaders()
                    .getFirst(ExternalBoundaryFilter.REQUEST_ID);
        }
        String safeRequestId = requestId == null ? "" : requestId;
        byte[] body = ("{\"code\":\"" + code + "\",\"message\":\"" + message
                + "\",\"requestId\":\"" + safeRequestId + "\"}")
                .getBytes(StandardCharsets.UTF_8);
        exchange.getResponse().setStatusCode(status);
        exchange.getResponse().getHeaders().setContentType(MediaType.APPLICATION_JSON);
        exchange.getResponse().getHeaders().setContentLength(body.length);
        DataBuffer buffer = exchange.getResponse().bufferFactory().wrap(body);
        return exchange.getResponse().writeWith(Mono.just(buffer));
    }

    /** Provides the Spring Cloud Gateway Redis token-bucket implementation. */
    @Configuration
    static class RateLimiterConfiguration {
        @Bean
        RedisRateLimiter gatewayRedisRateLimiter(
                @Value("${ray.gateway.rate-limit.replenish-rate:20}") int replenishRate,
                @Value("${ray.gateway.rate-limit.burst-capacity:40}") long burstCapacity,
                @Value("${ray.gateway.rate-limit.requested-tokens:1}") int requestedTokens) {
            if (replenishRate < 1 || burstCapacity < replenishRate || requestedTokens < 1) {
                throw new IllegalStateException("Invalid Gateway rate-limit capacity");
            }
            return new RedisRateLimiter(replenishRate, burstCapacity, requestedTokens);
        }
    }
}
