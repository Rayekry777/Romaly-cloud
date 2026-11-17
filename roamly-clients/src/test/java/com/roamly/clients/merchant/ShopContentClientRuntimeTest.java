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

/** 真实HTTP验证门店内容客户端只发送无Bearer的签名GET且失败不重试。 */
@SpringBootTest(classes = ShopContentClientRuntimeTest.Config.class,
        webEnvironment = SpringBootTest.WebEnvironment.NONE)
class ShopContentClientRuntimeTest {
    @Configuration
    @EnableAutoConfiguration
    @EnableFeignClients(clients = ShopContentClient.class)
    static class Config {}

    static final String TRACE = "00-42345678901234567890123456789012-4234567890123456-01";
    static final KeyPair KEYS = keys();
    static final AtomicInteger CALLS = new AtomicInteger();
    static final ExecutorService EXECUTOR = Executors.newCachedThreadPool();
    static final HttpServer SERVER = server();

    @Autowired ShopContentClient client;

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
                    String path = exchange.getRequestURI().getRawPath();
                    boolean summary = path.matches(ShopContentClientConfiguration.PATH);
                    boolean availability = path.matches(ShopContentClientConfiguration.AVAILABILITY_PATH);
                    boolean placement = ShopContentClientConfiguration.PLACEMENT_PATH.equals(path);
                    boolean city = path.matches(ShopContentClientConfiguration.CITY_PATH);
                    boolean valid = (summary || availability || placement || city)
                            && "GET".equals(exchange.getRequestMethod()) && body.length == 0
                            && ServiceRequestProof.verify(headers.getFirst(ServiceRequestProof.TOKEN),
                                    KEYS.getPublic(), signed, Clock.systemUTC()) != null
                            && headers.getFirst("Authorization") == null
                            && headers.getFirst("TX_XID") == null
                            && headers.getFirst("Idempotency-Key") == null;
                    int status = valid && !exchange.getRequestURI().getRawPath().contains("503")
                            ? 200 : valid ? 503 : 401;
                    String success = placement
                            ? "{\"shopId\":\"9\",\"cityCode\":\"310100\",\"districtCode\":\"310101\",\"locationLabel\":\"地址\"}"
                            : availability ? "{\"id\":\"9007199254740993\"}"
                            : city ? "{\"code\":\"310100\"}"
                            : "{\"id\":\"9007199254740993\",\"name\":\"门店\",\"typeId\":\"3\",\"cover\":\"/a.png\",\"address\":\"地址\",\"score\":49}";
                    byte[] response = (status == 200
                            ? success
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
        registry.add("spring.cloud.openfeign.client.config.shopContentClient.url",
                () -> "http://127.0.0.1:" + SERVER.getAddress().getPort());
        registry.add("ray.internal.caller", () -> "unused");
        registry.add("ray.internal.key-id", () -> "unused");
        registry.add("ray.internal.private-key", () -> "invalid-global-key");
        registry.add("ray.internal.shop-content.caller", () -> "roamly-content");
        registry.add("ray.internal.shop-content.key-id", () -> "content-shop-v1");
        registry.add("ray.internal.shop-content.private-key",
                () -> Base64.getEncoder().encodeToString(KEYS.getPrivate().getEncoded()));
    }

    @AfterAll static void stop() { SERVER.stop(0); EXECUTOR.shutdownNow(); }

    @Test
    void queryCarriesOnlySignedServiceContextAndStringIds() {
        var result = client.summary("9007199254740993", "request-shop-content", TRACE);
        assertEquals("9007199254740993", result.id());
        assertEquals("3", result.typeId());
        assertEquals(49, result.score());
    }

    @Test
    void unavailableQueryIsNotRetried() {
        int before = CALLS.get();
        assertEquals(503, assertThrows(FeignException.class,
                () -> client.summary("503", "request-failure", TRACE)).status());
        assertEquals(before + 1, CALLS.get());
    }

    @Test
    void placementQueryBindsExactQueryIntoSignature() {
        var result = client.placement(true, null, "9", null, null, null,
                "request-post-placement", TRACE);
        assertEquals("9", result.shopId());
        assertEquals("310101", result.districtCode());
    }

    @Test
    void cityQueryUsesExactReadOnlyPath() {
        var result = client.city("310100", "request-content-city", TRACE);
        assertEquals("310100", result.code());
    }

    @Test
    void availabilityQueryUsesExactReadOnlyPath() {
        var result = client.availability("9007199254740993", "request-content-shop", TRACE);
        assertEquals("9007199254740993", result.id());
    }
}
