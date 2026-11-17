package com.roamly.clients.trade;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.roamly.infrastructure.security.ServiceRequestProof;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.time.Clock;
import java.util.Base64;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.cloud.openfeign.EnableFeignClients;
import org.springframework.context.annotation.Configuration;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** 验证product到trade只发送签名GET并保留Long字符串ID。 */
@SpringBootTest(classes = TradeProductOrderClientRuntimeTest.Config.class,
        webEnvironment = SpringBootTest.WebEnvironment.NONE)
class TradeProductOrderClientRuntimeTest {
    @Configuration @EnableAutoConfiguration
    @EnableFeignClients(clients = TradeProductOrderClient.class)
    static class Config {}

    static final String TRACE = "00-12345678901234567890123456789012-1234567890123456-01";
    static final KeyPair KEYS = keys();
    static final ExecutorService EXECUTOR = Executors.newCachedThreadPool();
    static final HttpServer SERVER = server();

    @Autowired TradeProductOrderClient client;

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
                    String path = exchange.getRequestURI().getRawPath();
                    var headers = exchange.getRequestHeaders();
                    var request = new ServiceRequestProof.Request("roamly-trade",
                            headers.getFirst(ServiceRequestProof.CALLER), exchange.getRequestMethod(), path,
                            exchange.getRequestURI().getRawQuery(),
                            headers.getFirst(ServiceRequestProof.REQUEST_ID), headers.getFirst("traceparent"),
                            null, null, null, null);
                    boolean valid = "GET".equals(exchange.getRequestMethod()) && body.length == 0
                            && path.equals("/internal/v1/products/9007199254740993/order-existence")
                            && headers.getFirst("Authorization") == null && headers.getFirst("TX_XID") == null
                            && headers.getFirst("Idempotency-Key") == null
                            && ServiceRequestProof.verify(headers.getFirst(ServiceRequestProof.TOKEN),
                                    KEYS.getPublic(), request, Clock.systemUTC()) != null;
                    byte[] response = "{\"productId\":\"9007199254740993\",\"hasOrders\":true}"
                            .getBytes(java.nio.charset.StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().set("Content-Type", "application/json");
                    exchange.sendResponseHeaders(valid ? 200 : 401, response.length);
                    exchange.getResponseBody().write(response);
                } finally { exchange.close(); }
            });
            server.start();
            return server;
        } catch (Exception exception) {
            throw new IllegalStateException(exception);
        }
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.cloud.openfeign.client.config.tradeProductOrderClient.url",
                () -> "http://127.0.0.1:" + SERVER.getAddress().getPort());
        registry.add("ray.internal.caller", () -> "roamly-product");
        registry.add("ray.internal.key-id", () -> "unused");
        registry.add("ray.internal.private-key", () -> "invalid-global-key");
        registry.add("ray.internal.trade-product.caller", () -> "roamly-product");
        registry.add("ray.internal.trade-product.key-id", () -> "product-trade-order-v1");
        registry.add("ray.internal.trade-product.private-key",
                () -> Base64.getEncoder().encodeToString(KEYS.getPrivate().getEncoded()));
    }

    @AfterAll static void stop() { SERVER.stop(0); EXECUTOR.shutdownNow(); }

    @Test
    void signsOnlyTheProductOrderExistencePath() {
        var result = client.query("9007199254740993", "request-trade-product", TRACE);
        assertEquals("9007199254740993", result.productId());
        assertTrue(result.hasOrders());
    }
}
