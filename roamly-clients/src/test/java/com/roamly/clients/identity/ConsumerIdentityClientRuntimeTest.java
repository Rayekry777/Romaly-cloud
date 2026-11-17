package com.roamly.clients.identity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.roamly.infrastructure.security.ServiceRequestProof;
import com.sun.net.httpserver.HttpServer;
import feign.FeignException;
import java.net.InetSocketAddress;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.time.Clock;
import java.util.Base64;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.cloud.openfeign.EnableFeignClients;
import org.springframework.context.annotation.Configuration;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** 真实HTTP验证消费者会话与摘要使用同一专用身份，但严格隔离Bearer和查询范围。 */
@SpringBootTest(classes = ConsumerIdentityClientRuntimeTest.Config.class,
        webEnvironment = SpringBootTest.WebEnvironment.NONE)
class ConsumerIdentityClientRuntimeTest {
    @Configuration
    @EnableAutoConfiguration
    @EnableFeignClients(clients = ConsumerIdentityClient.class)
    static class Config {}

    static final String TRACE = "00-12345678901234567890123456789012-1234567890123456-01";
    static final KeyPair KEYS = keys();
    static final AtomicInteger UNAVAILABLE = new AtomicInteger();
    static final ExecutorService EXECUTOR = Executors.newCachedThreadPool();
    static final HttpServer SERVER = server();

    @Autowired ConsumerIdentityClient client;

    static KeyPair keys() {
        try { return KeyPairGenerator.getInstance("Ed25519").generateKeyPair(); }
        catch (Exception exception) { throw new IllegalStateException(exception); }
    }

    static HttpServer server() {
        try {
            var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.setExecutor(EXECUTOR);
            server.createContext("/", exchange -> {
                try {
                    byte[] body = exchange.getRequestBody().readAllBytes();
                    var headers = exchange.getRequestHeaders();
                    String path = exchange.getRequestURI().getRawPath();
                    String authorization = headers.getFirst("Authorization");
                    var request = new ServiceRequestProof.Request(
                            "roamly-identity", headers.getFirst(ServiceRequestProof.CALLER),
                            exchange.getRequestMethod(), path, exchange.getRequestURI().getRawQuery(),
                            headers.getFirst(ServiceRequestProof.REQUEST_ID), headers.getFirst("traceparent"),
                            authorization, null, null, null);
                    boolean valid = ServiceRequestProof.verify(headers.getFirst(ServiceRequestProof.TOKEN),
                            KEYS.getPublic(), request, Clock.systemUTC()) != null
                            && exchange.getRequestMethod().equals("GET") && body.length == 0
                            && exchange.getRequestURI().getRawQuery() == null
                            && headers.getFirst("TX_XID") == null && headers.getFirst("Idempotency-Key") == null;
                    boolean session = path.equals("/internal/v1/consumers/session");
                    boolean summary = path.matches("/internal/v1/consumers/[1-9][0-9]*");
                    boolean contentProfile = path.matches(
                            "/internal/v1/consumers/[1-9][0-9]*/content-profile");
                    valid &= (session && "Bearer opaque-consumer".equals(authorization))
                            || ((summary || contentProfile) && authorization == null);
                    int status = valid ? 200 : 401;
                    if (path.endsWith("/503")) {
                        UNAVAILABLE.incrementAndGet();
                        status = 503;
                    }
                    String payload = contentProfile
                            ? "{\"id\":\"9007199254740993\",\"currentCityCode\":\"310100\"}"
                            : "{\"id\":\"9007199254740993\",\"nickName\":\"旅人\",\"icon\":null}";
                    byte[] response = payload
                            .getBytes(java.nio.charset.StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().set("Content-Type", "application/json");
                    exchange.sendResponseHeaders(status, response.length);
                    exchange.getResponseBody().write(response);
                } finally { exchange.close(); }
            });
            server.start();
            return server;
        } catch (Exception exception) { throw new IllegalStateException(exception); }
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.cloud.openfeign.client.config.consumerIdentityClient.url",
                () -> "http://127.0.0.1:" + SERVER.getAddress().getPort());
        registry.add("ray.internal.caller", () -> "roamly-verification");
        registry.add("ray.internal.key-id", () -> "unused");
        registry.add("ray.internal.private-key", () -> "invalid-global-key");
        registry.add("ray.internal.consumer-identity.caller", () -> "roamly-merchant");
        registry.add("ray.internal.consumer-identity.key-id", () -> "merchant-review-consumer-v1");
        registry.add("ray.internal.consumer-identity.private-key",
                () -> Base64.getEncoder().encodeToString(KEYS.getPrivate().getEncoded()));
    }

    @AfterAll
    static void stop() { SERVER.stop(0); EXECUTOR.shutdownNow(); }

    @Test
    void sessionBindsBearerAndReturnsStringIdentifier() {
        var result = client.session("Bearer opaque-consumer", "request-session", TRACE);
        assertEquals("9007199254740993", result.id());
        assertEquals("旅人", result.nickName());
    }

    @Test
    void summaryDoesNotForwardBearerOrSecurityFields() {
        var result = client.summary("9007199254740993", "request-summary", TRACE);
        assertEquals("9007199254740993", result.id());
        assertNull(result.icon());
    }

    @Test
    void summaryFailureIsNotRetriedOrConvertedToIdentity() {
        int before = UNAVAILABLE.get();
        assertEquals(503, assertThrows(FeignException.class,
                () -> client.summary("503", "request-failure", TRACE)).status());
        assertEquals(before + 1, UNAVAILABLE.get());
    }

    @Test
    void contentProfileDoesNotForwardBearerOrPrivateProfileFields() {
        var result = client.contentProfile("9007199254740993", "request-profile", TRACE);
        assertEquals("9007199254740993", result.id());
        assertEquals("310100", result.currentCityCode());
    }
}
