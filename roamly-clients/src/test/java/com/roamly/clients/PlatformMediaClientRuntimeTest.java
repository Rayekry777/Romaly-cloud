package com.roamly.clients;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.roamly.api.platform.ApplicationMediaCommand;
import com.roamly.api.platform.MerchantAvatarBindingCommand;
import com.roamly.api.platform.ReviewMediaBindingCommand;
import com.roamly.api.platform.ReviewMediaOperationCommand;
import com.roamly.infrastructure.security.ServiceRequestProof;
import com.sun.net.httpserver.HttpServer;
import feign.FeignException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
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

/** 真实HTTP验证申请媒体客户端的路径白名单、正文签名、DTO和禁用重试。 */
@SpringBootTest(classes = PlatformMediaClientRuntimeTest.Config.class,
        webEnvironment = SpringBootTest.WebEnvironment.NONE)
class PlatformMediaClientRuntimeTest {
    @Configuration @EnableAutoConfiguration
    @EnableFeignClients(clients = PlatformMediaClient.class)
    static class Config {}

    static final String TRACE = "00-12345678901234567890123456789012-1234567890123456-01";
    static final KeyPair KEYS = keys();
    static final AtomicInteger CALLS = new AtomicInteger();
    static final ExecutorService EXECUTOR = Executors.newCachedThreadPool();
    static final HttpServer SERVER = server();

    @Autowired PlatformMediaClient client;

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
                    String path = exchange.getRequestURI().getRawPath();
                    String method = exchange.getRequestMethod();
                    String key = headers.getFirst("Idempotency-Key");
                    var signed = new ServiceRequestProof.Request(
                            "roamly-platform", headers.getFirst(ServiceRequestProof.CALLER), method, path, null,
                            headers.getFirst(ServiceRequestProof.REQUEST_ID), headers.getFirst("traceparent"),
                            null, null, key, body);
                    boolean valid = ServiceRequestProof.verify(headers.getFirst(ServiceRequestProof.TOKEN),
                            KEYS.getPublic(), signed, Clock.systemUTC()) != null
                            && headers.getFirst("Authorization") == null && headers.getFirst("TX_XID") == null;
                    boolean content = path.matches(
                            "/internal/v1/business-media/applications/[1-9][0-9]*/media/[1-9][0-9]*/content");
                    boolean query = path.endsWith("application-snapshots")
                            || path.endsWith("binding-snapshots") || content;
                    valid &= query ? key == null : key != null;
                    valid &= content ? method.equals("GET") : method.equals("POST");
                    String request = new String(body, StandardCharsets.UTF_8);
                    int status = valid ? (request.contains("\"applicationId\":\"503\"") ? 503 : 200) : 401;
                    if (content) {
                        byte[] response = new byte[] {1, 2, 3};
                        exchange.getResponseHeaders().set("Content-Type", "image/png");
                        exchange.getResponseHeaders().set("Content-Disposition",
                                "inline; filename=license.png");
                        exchange.sendResponseHeaders(status, response.length);
                        exchange.getResponseBody().write(response);
                        return;
                    }
                    String responseJson = path.contains("review-media")
                            ? "{\"reviewId\":\"20\",\"operationId\":\"review-operation\",\"state\":\"PREPARED\",\"media\":[{\"id\":\"9007199254740993\",\"url\":\"/media/user/review/8/2030/12/a.png\",\"mimeType\":\"image/png\",\"size\":2,\"width\":1,\"height\":1}]}"
                            : path.contains("merchant-avatar")
                            ? "{\"avatar\":{\"id\":\"9007199254740993\",\"purpose\":\"MERCHANT_AVATAR\",\"purposeLabel\":\"商户头像\",\"originalFilename\":\"avatar.png\",\"mimeType\":\"image/png\",\"byteSize\":2,\"width\":320,\"height\":320,\"contentUrl\":\"/v1/merchant/business-media/images/9007199254740993/content\"},\"previousMediaId\":\"8\"}"
                            : "{\"media\":[{\"id\":\"9007199254740993\",\"purpose\":\"LICENSE\",\"purposeLabel\":\"营业执照\",\"originalFilename\":\"license.png\",\"mimeType\":\"image/png\",\"byteSize\":2,\"width\":320,\"height\":320,\"contentUrl\":\"/v1/merchant/business-media/images/9007199254740993/content\"}]}";
                    byte[] response = responseJson.getBytes(StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().set("Content-Type", "application/json");
                    exchange.sendResponseHeaders(status, response.length);
                    exchange.getResponseBody().write(response);
                } finally { exchange.close(); }
            });
            server.start();
            return server;
        } catch (Exception exception) { throw new IllegalStateException(exception); }
    }

    @DynamicPropertySource static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.cloud.openfeign.client.config.platformMediaClient.url",
                () -> "http://127.0.0.1:" + SERVER.getAddress().getPort());
        registry.add("spring.cloud.openfeign.client.config.platformMediaClient.connectTimeout", () -> 300);
        registry.add("spring.cloud.openfeign.client.config.platformMediaClient.readTimeout", () -> 300);
        registry.add("ray.internal.caller", () -> "roamly-merchant");
        registry.add("ray.internal.key-id", () -> "merchant-media-v1");
        registry.add("ray.internal.private-key", () -> "invalid-global-key");
        registry.add("ray.internal.media.caller", () -> "roamly-merchant");
        registry.add("ray.internal.media.key-id", () -> "merchant-media-v1");
        registry.add("ray.internal.media.private-key",
                () -> Base64.getEncoder().encodeToString(KEYS.getPrivate().getEncoded()));
    }

    @AfterAll static void stop() { SERVER.stop(0); EXECUTOR.shutdownNow(); }

    @Test void commandsAndQueryCarryOnlySignedServiceContext() {
        var command = new ApplicationMediaCommand("8", "20", "9", List.of("10"));
        assertEquals("9007199254740993",
                client.validateAndRenew("renew-command", command, "request-renew", TRACE).media().getFirst().id());
        assertEquals("9007199254740993",
                client.bind("binding-command", command, "request-bind", TRACE).media().getFirst().id());
        var snapshot = client.snapshot(command, "request-query", TRACE);
        assertEquals("LICENSE", snapshot.media().getFirst().purpose());
        assertFalse(snapshot.media().isEmpty());
        var content = client.applicationContent("20", "9", "request-content", TRACE);
        assertEquals("image/png", content.getHeaders().getContentType().toString());
        assertEquals(3, content.getBody().length);
        var avatar = new MerchantAvatarBindingCommand("8", "9", "8");
        assertEquals("MERCHANT_AVATAR", client.prepareMerchantAvatar(
                "avatar-prepare", avatar, "request-avatar-prepare", TRACE).avatar().purpose());
        assertEquals("8", client.releasePreviousMerchantAvatar(
                "avatar-release", avatar, "request-avatar-release", TRACE).previousMediaId());
        var review = new ReviewMediaBindingCommand("20", "8", List.of("9"), "review-operation");
        assertEquals("9007199254740993", client.prepareReviewMedia(
                "review-prepare", review, "request-review-prepare", TRACE).media().getFirst().id());
        var operation = new ReviewMediaOperationCommand("20", "review-operation");
        assertEquals("PREPARED", client.commitReviewMedia(
                "review-commit", operation, "request-review-commit", TRACE).state());
        assertEquals("PREPARED", client.rollbackReviewMedia(
                "review-rollback", operation, "request-review-rollback", TRACE).state());
        assertEquals("PREPARED", client.reviewMediaSnapshot(
                operation, "request-review-snapshot", TRACE).state());
    }

    @Test void unavailableCommandIsNotRetriedOrConvertedToSuccess() {
        int before = CALLS.get();
        var unavailable = new ApplicationMediaCommand("8", "503", "9", List.of());
        assertEquals(503, assertThrows(FeignException.class,
                () -> client.bind("binding-failure", unavailable, "request-failure", TRACE)).status());
        assertEquals(before + 1, CALLS.get());
    }
}
