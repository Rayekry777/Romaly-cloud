package com.roamly.clients.merchant;

import static org.junit.jupiter.api.Assertions.assertEquals;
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

/** 真实HTTP验证product门店客户端只发送签名GET且失败不重试。 */
@SpringBootTest(classes = ShopProductClientRuntimeTest.Config.class,
        webEnvironment = SpringBootTest.WebEnvironment.NONE)
class ShopProductClientRuntimeTest {
    @Configuration
    @EnableAutoConfiguration
    @EnableFeignClients(clients = ShopProductClient.class)
    static class Config {}

    static final String TRACE = "00-72345678901234567890123456789012-7234567890123456-01";
    static final KeyPair KEYS = keys();
    static final AtomicInteger CALLS = new AtomicInteger();
    static final ExecutorService EXECUTOR = Executors.newCachedThreadPool();
    static final HttpServer SERVER = server();

    @Autowired ShopProductClient client;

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
                    CALLS.incrementAndGet();
                    byte[] body = exchange.getRequestBody().readAllBytes();
                    var headers = exchange.getRequestHeaders();
                    var signed = new ServiceRequestProof.Request("roamly-merchant",
                            headers.getFirst(ServiceRequestProof.CALLER), exchange.getRequestMethod(),
                            exchange.getRequestURI().getRawPath(), exchange.getRequestURI().getRawQuery(),
                            headers.getFirst(ServiceRequestProof.REQUEST_ID), headers.getFirst("traceparent"),
                            headers.getFirst("Authorization"), headers.getFirst("TX_XID"),
                            headers.getFirst("Idempotency-Key"), null);
                    boolean review = ShopProductClientConfiguration.REVIEW_PATH.equals(
                            exchange.getRequestURI().getRawPath())
                            && java.util.Set.of("shopIds=9%2C10", "shopIds=9,10").stream()
                                    .anyMatch(value -> value.equalsIgnoreCase(
                                            exchange.getRequestURI().getRawQuery()));
                    boolean valid = (exchange.getRequestURI().getRawPath()
                            .matches(ShopProductClientConfiguration.PATH) || review)
                            && "GET".equals(exchange.getRequestMethod()) && body.length == 0
                            && ServiceRequestProof.verify(headers.getFirst(ServiceRequestProof.TOKEN),
                                    KEYS.getPublic(), signed, Clock.systemUTC()) != null
                            && headers.getFirst("Authorization") == null
                            && headers.getFirst("TX_XID") == null
                            && headers.getFirst("Idempotency-Key") == null;
                    int status = valid && !exchange.getRequestURI().getRawPath().contains("503") ? 200 : valid ? 503 : 401;
                    byte[] response = (status == 200 && review
                            ? "[{\"id\":\"9\",\"name\":\"门店\",\"score\":49,\"status\":\"ACTIVE\",\"merchantAccountId\":\"7\",\"merchantName\":\"商户\"}]"
                            : status == 200
                            ? "{\"id\":\"9007199254740993\",\"name\":\"门店\",\"typeId\":\"3\",\"cover\":\"/a.png\",\"address\":\"地址\",\"score\":49,\"status\":\"ACTIVE\"}"
                            : "{\"code\":\"SERVICE_UNAVAILABLE\",\"message\":\"暂不可用\",\"fieldErrors\":[]}")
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
        registry.add("spring.cloud.openfeign.client.config.shopProductClient.url",
                () -> "http://127.0.0.1:" + SERVER.getAddress().getPort());
        registry.add("ray.internal.shop-product.caller", () -> "roamly-product");
        registry.add("ray.internal.shop-product.key-id", () -> "product-shop-v1");
        registry.add("ray.internal.shop-product.private-key",
                () -> Base64.getEncoder().encodeToString(KEYS.getPrivate().getEncoded()));
    }

    @AfterAll static void stop() { SERVER.stop(0); EXECUTOR.shutdownNow(); }

    @Test
    void queryCarriesOnlySignedServiceContextAndStatus() {
        var result = client.snapshot("9007199254740993", "request-product-shop", TRACE);
        assertEquals("9007199254740993", result.id());
        assertEquals("ACTIVE", result.status());
    }

    @Test
    void unavailableQueryIsNotRetried() {
        int before = CALLS.get();
        assertEquals(503, assertThrows(FeignException.class,
                () -> client.snapshot("503", "request-product-failure", TRACE)).status());
        assertEquals(before + 1, CALLS.get());
    }

    @Test
    void batchReviewQueryCarriesSignedQueryWithoutBearer() {
        var result = client.reviewSnapshots("9,10", "request-product-review", TRACE);
        assertEquals(1, result.size());
        assertEquals("7", result.getFirst().merchantAccountId());
    }
}
