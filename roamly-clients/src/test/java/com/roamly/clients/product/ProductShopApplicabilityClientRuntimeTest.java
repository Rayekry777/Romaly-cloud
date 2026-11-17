package com.roamly.clients.product;

import static org.junit.jupiter.api.Assertions.*;

import com.roamly.infrastructure.security.ServiceRequestProof;
import com.sun.net.httpserver.HttpServer;
import feign.FeignException;
import java.net.InetSocketAddress;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.time.Clock;
import java.util.Base64;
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

/** 真实HTTP证明独立Feign客户端签名、字段及失败不重试。 */
@SpringBootTest(classes = ProductShopApplicabilityClientRuntimeTest.Config.class, webEnvironment = SpringBootTest.WebEnvironment.NONE)
class ProductShopApplicabilityClientRuntimeTest {
    @Configuration @EnableAutoConfiguration @EnableFeignClients(clients = ProductShopApplicabilityClient.class)
    static class Config {}
    static final String TRACE = "00-12345678901234567890123456789012-1234567890123456-01";
    static final KeyPair KEYS = keys();
    static final AtomicInteger CALLS = new AtomicInteger();
    static final HttpServer SERVER = server();
    @Autowired ProductShopApplicabilityClient client;

    @Test void signedReadReturnsMinimalAssociation() {
        var value = client.read("31", "request-applicability-31", TRACE);
        assertEquals("31", value.productId()); assertEquals("9007199254740993", value.shopId());
        assertNull(client.read("32", "request-applicability-32", TRACE).shopId());
    }
    @Test void unavailableIsNotRetried() {
        int before = CALLS.get();
        assertEquals(503, assertThrows(FeignException.class, () -> client.read("503", "request-applicability-503", TRACE)).status());
        assertEquals(before + 1, CALLS.get());
    }
    @DynamicPropertySource static void properties(DynamicPropertyRegistry registry) {
        registry.add("ray.product.shop-applicability-url", () -> "http://127.0.0.1:" + SERVER.getAddress().getPort());
        registry.add("ray.internal.product-shop-applicability.caller", () -> "roamly-merchant");
        registry.add("ray.internal.product-shop-applicability.key-id", () -> "merchant-applicability-v1");
        registry.add("ray.internal.product-shop-applicability.private-key", () -> Base64.getEncoder().encodeToString(KEYS.getPrivate().getEncoded()));
    }
    @AfterAll static void stop() { SERVER.stop(0); }
    static HttpServer server() {
        try {
            var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/", exchange -> {
                try {
                    CALLS.incrementAndGet(); var h = exchange.getRequestHeaders();
                    var proof = new ServiceRequestProof.Request("roamly-product", h.getFirst(ServiceRequestProof.CALLER), exchange.getRequestMethod(),
                            exchange.getRequestURI().getRawPath(), exchange.getRequestURI().getRawQuery(), h.getFirst(ServiceRequestProof.REQUEST_ID),
                            h.getFirst("traceparent"), h.getFirst("Authorization"), h.getFirst("TX_XID"), h.getFirst("Idempotency-Key"), new byte[0]);
                    boolean valid = "GET".equals(exchange.getRequestMethod()) && exchange.getRequestURI().getRawQuery() == null
                            && exchange.getRequestBody().readAllBytes().length == 0 && h.getFirst("Authorization") == null
                            && h.getFirst("TX_XID") == null && h.getFirst("Idempotency-Key") == null
                            && ServiceRequestProof.verify(h.getFirst(ServiceRequestProof.TOKEN), KEYS.getPublic(), proof, Clock.systemUTC()) != null;
                    String id = exchange.getRequestURI().getRawPath().split("/")[4];
                    int status = !valid ? 401 : "503".equals(id) ? 503 : 200;
                    byte[] body = (status == 200 ? "{\"productId\":\"" + id + "\",\"shopId\":"
                            + ("32".equals(id) ? "null" : "\"9007199254740993\"") + "}" : "{\"code\":\"UNAVAILABLE\"}").getBytes(java.nio.charset.StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().set("Content-Type", "application/json"); exchange.sendResponseHeaders(status, body.length);
                    exchange.getResponseBody().write(body);
                } finally { exchange.close(); }
            });
            server.start(); return server;
        } catch (Exception exception) { throw new IllegalStateException(exception); }
    }
    static KeyPair keys() {
        try { return KeyPairGenerator.getInstance("Ed25519").generateKeyPair(); }
        catch (Exception exception) { throw new IllegalStateException(exception); }
    }
}
