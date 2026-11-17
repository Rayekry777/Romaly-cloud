package com.roamly.clients.trade;

import com.roamly.clients.platform.ReviewMediaClient;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.roamly.api.platform.ReviewMediaBindingCommand;
import com.roamly.api.platform.ReviewMediaOperationCommand;
import com.roamly.infrastructure.security.ServiceRequestProof;
import com.sun.net.httpserver.HttpServer;
import feign.FeignException;
import java.net.InetSocketAddress;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.time.Clock;
import java.util.Base64;
import java.util.List;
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

/** 验证trade资格与platform点评媒体使用分离密钥、固定路径、无重试和最小DTO。 */
@SpringBootTest(classes = ReviewDomainClientsRuntimeTest.Config.class,
        webEnvironment = SpringBootTest.WebEnvironment.NONE)
class ReviewDomainClientsRuntimeTest {
    @Configuration @EnableAutoConfiguration
    @EnableFeignClients(clients = {TradeEligibilityClient.class, ReviewMediaClient.class})
    static class Config {}

    static final String TRACE = "00-12345678901234567890123456789012-1234567890123456-01";
    static final KeyPair TRADE_KEYS = keys();
    static final KeyPair MEDIA_KEYS = keys();
    static final AtomicInteger FAILED_MEDIA_CALLS = new AtomicInteger();
    static final ExecutorService EXECUTOR = Executors.newCachedThreadPool();
    static final HttpServer SERVER = server();

    @Autowired TradeEligibilityClient trade;
    @Autowired ReviewMediaClient media;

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
                    boolean tradePath = path.startsWith("/internal/v1/consumption-eligibility/");
                    String audience = tradePath ? "roamly-trade" : "roamly-platform";
                    KeyPair keys = tradePath ? TRADE_KEYS : MEDIA_KEYS;
                    String idempotency = headers.getFirst("Idempotency-Key");
                    var request = new ServiceRequestProof.Request(
                            audience, headers.getFirst(ServiceRequestProof.CALLER),
                            exchange.getRequestMethod(), path, exchange.getRequestURI().getRawQuery(),
                            headers.getFirst(ServiceRequestProof.REQUEST_ID), headers.getFirst("traceparent"),
                            null, null, idempotency, body.length == 0 ? null : body);
                    boolean valid = ServiceRequestProof.verify(headers.getFirst(ServiceRequestProof.TOKEN),
                            keys.getPublic(), request, Clock.systemUTC()) != null
                            && headers.getFirst("Authorization") == null && headers.getFirst("TX_XID") == null;
                    boolean snapshot = path.endsWith("binding-snapshots");
                    valid &= tradePath
                            ? exchange.getRequestMethod().equals("GET") && body.length == 0 && idempotency == null
                            : exchange.getRequestMethod().equals("POST")
                                && (snapshot ? idempotency == null : idempotency != null);
                    String requestBody = new String(body, java.nio.charset.StandardCharsets.UTF_8);
                    int status = valid ? 200 : 401;
                    if (!tradePath && requestBody.contains("\"reviewId\":\"503\"")) {
                        FAILED_MEDIA_CALLS.incrementAndGet();
                        status = 503;
                    }
                    String response = tradePath
                            ? "{\"eligible\":true,\"latestRedeemedVoucherId\":\"9007199254740993\"}"
                            : "{\"reviewId\":\"20\",\"operationId\":\"review-operation\",\"state\":\"PREPARED\",\"media\":[{\"id\":\"9007199254740993\",\"url\":\"/media/user/review/8/2030/12/a.png\",\"mimeType\":\"image/png\",\"size\":2,\"width\":1,\"height\":1}]}";
                    byte[] bytes = response.getBytes(java.nio.charset.StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().set("Content-Type", "application/json");
                    exchange.sendResponseHeaders(status, bytes.length);
                    exchange.getResponseBody().write(bytes);
                } finally { exchange.close(); }
            });
            server.start();
            return server;
        } catch (Exception exception) { throw new IllegalStateException(exception); }
    }

    @DynamicPropertySource static void properties(DynamicPropertyRegistry registry) {
        String base = "http://127.0.0.1:" + SERVER.getAddress().getPort();
        registry.add("spring.cloud.openfeign.client.config.tradeEligibilityClient.url", () -> base);
        registry.add("spring.cloud.openfeign.client.config.reviewMediaClient.url", () -> base);
        registry.add("ray.internal.caller", () -> "roamly-merchant");
        registry.add("ray.internal.key-id", () -> "unused");
        registry.add("ray.internal.private-key", () -> "invalid-global-key");
        registry.add("ray.internal.trade.caller", () -> "roamly-merchant");
        registry.add("ray.internal.trade.key-id", () -> "merchant-trade-review-v1");
        registry.add("ray.internal.trade.private-key",
                () -> Base64.getEncoder().encodeToString(TRADE_KEYS.getPrivate().getEncoded()));
        registry.add("ray.internal.review-media.caller", () -> "roamly-merchant");
        registry.add("ray.internal.review-media.key-id", () -> "merchant-review-media-v1");
        registry.add("ray.internal.review-media.private-key",
                () -> Base64.getEncoder().encodeToString(MEDIA_KEYS.getPrivate().getEncoded()));
    }

    @AfterAll static void stop() { SERVER.stop(0); EXECUTOR.shutdownNow(); }

    @Test void eligibilityUsesTradeOnlyIdentityAndReturnsStringVoucherId() {
        var result = trade.query("8", "20", "request-trade", TRACE);
        assertEquals(true, result.eligible());
        assertEquals("9007199254740993", result.latestRedeemedVoucherId());
    }

    @Test void reviewCommandsUseReviewOnlyIdentityAndPreserveOrderedMedia() {
        var command = new ReviewMediaBindingCommand("20", "8", List.of("9"), "review-operation");
        assertEquals("9007199254740993",
                media.prepare("review-prepare", command, "request-prepare", TRACE).media().getFirst().id());
        var operation = new ReviewMediaOperationCommand("20", "review-operation");
        assertEquals("PREPARED", media.commit("review-commit", operation, "request-commit", TRACE).state());
        assertEquals("PREPARED", media.rollback("review-rollback", operation, "request-rollback", TRACE).state());
        assertEquals("PREPARED", media.snapshot(operation, "request-snapshot", TRACE).state());
    }

    @Test void mediaFailureIsNotRetriedOrConvertedToSuccess() {
        int before = FAILED_MEDIA_CALLS.get();
        var operation = new ReviewMediaOperationCommand("503", "review-operation");
        assertEquals(503, assertThrows(FeignException.class,
                () -> media.commit("review-failure", operation, "request-failure", TRACE)).status());
        assertEquals(before + 1, FAILED_MEDIA_CALLS.get());
    }
}
