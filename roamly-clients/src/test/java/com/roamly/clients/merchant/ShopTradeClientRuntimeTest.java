package com.roamly.clients.merchant;

import static org.junit.jupiter.api.Assertions.assertEquals;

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

/** 真实HTTP验证trade只以专用签名读取门店营业事实。 */
@SpringBootTest(classes = ShopTradeClientRuntimeTest.Config.class,
        webEnvironment = SpringBootTest.WebEnvironment.NONE)
class ShopTradeClientRuntimeTest {
    @Configuration @EnableAutoConfiguration
    @EnableFeignClients(clients = ShopTradeClient.class)
    static class Config {}

    static final String TRACE = "00-12345678901234567890123456789012-1234567890123456-01";
    static final KeyPair KEYS = keys();
    static final ExecutorService EXECUTOR = Executors.newCachedThreadPool();
    static final HttpServer SERVER = server();
    @Autowired ShopTradeClient client;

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
                    var signed = new ServiceRequestProof.Request("roamly-merchant", "roamly-trade",
                            exchange.getRequestMethod(), path, null,
                            headers.getFirst(ServiceRequestProof.REQUEST_ID), headers.getFirst("traceparent"),
                            null, null, null, null);
                    boolean valid = "GET".equals(exchange.getRequestMethod()) && body.length == 0
                            && path.matches("/internal/v1/shops/31/trade-(availability|summary)")
                            && headers.getFirst("Authorization") == null
                            && headers.getFirst("TX_XID") == null
                            && headers.getFirst("Idempotency-Key") == null
                            && ServiceRequestProof.verify(headers.getFirst(ServiceRequestProof.TOKEN),
                                    KEYS.getPublic(), signed, Clock.systemUTC()) != null;
                    byte[] response = (path.endsWith("/trade-summary")
                            ? "{\"id\":\"31\",\"name\":\"停用门店\",\"cover\":\" cover \",\"score\":0}"
                            : "{\"shopId\":\"31\"}").getBytes(java.nio.charset.StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().set("Content-Type", "application/json");
                    exchange.sendResponseHeaders(valid ? 200 : 401, response.length);
                    exchange.getResponseBody().write(response);
                } finally { exchange.close(); }
            });
            server.start();
            return server;
        } catch (Exception exception) { throw new IllegalStateException(exception); }
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.cloud.openfeign.client.config.shopTradeClient.url",
                () -> "http://127.0.0.1:" + SERVER.getAddress().getPort());
        registry.add("ray.internal.caller", () -> "roamly-trade");
        registry.add("ray.internal.key-id", () -> "unused");
        registry.add("ray.internal.private-key", () -> "invalid");
        registry.add("ray.internal.shop-trade.caller", () -> "roamly-trade");
        registry.add("ray.internal.shop-trade.key-id", () -> "trade-shop-v1");
        registry.add("ray.internal.shop-trade.private-key",
                () -> Base64.getEncoder().encodeToString(KEYS.getPrivate().getEncoded()));
    }

    @AfterAll static void stop() { SERVER.stop(0); EXECUTOR.shutdownNow(); }

    @Test
    void signsOnlyMinimalAvailabilityRead() {
        assertEquals("31", client.availability("31", "request-shop-31", TRACE).shopId());
        assertEquals(" cover ", client.orderSummary("31", "request-order-shop-31", TRACE).cover());
    }
}
