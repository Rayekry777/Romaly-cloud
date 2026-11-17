package com.roamly.clients.platform;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.roamly.api.platform.PostMediaQuery;
import com.roamly.api.platform.PostMediaBindingCommand;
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

/** 真实HTTP验证动态媒体客户端只发送签名查询且失败不重试。 */
@SpringBootTest(classes = PostMediaClientRuntimeTest.Config.class,
        webEnvironment = SpringBootTest.WebEnvironment.NONE)
class PostMediaClientRuntimeTest {
    @Configuration
    @EnableAutoConfiguration
    @EnableFeignClients(clients = PostMediaClient.class)
    static class Config {}

    static final String TRACE = "00-32345678901234567890123456789012-3234567890123456-01";
    static final KeyPair KEYS = keys();
    static final AtomicInteger CALLS = new AtomicInteger();
    static final ExecutorService EXECUTOR = Executors.newCachedThreadPool();
    static final HttpServer SERVER = server();

    @Autowired PostMediaClient client;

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
                    var signed = new ServiceRequestProof.Request("roamly-platform",
                            headers.getFirst(ServiceRequestProof.CALLER), exchange.getRequestMethod(),
                            exchange.getRequestURI().getRawPath(), exchange.getRequestURI().getRawQuery(),
                            headers.getFirst(ServiceRequestProof.REQUEST_ID), headers.getFirst("traceparent"),
                            headers.getFirst("Authorization"), headers.getFirst("TX_XID"),
                            headers.getFirst("Idempotency-Key"), body);
                    String path = exchange.getRequestURI().getRawPath();
                    boolean summary = PostMediaClientConfiguration.SUMMARY_PATH.equals(path);
                    boolean command = PostMediaClientConfiguration.COMMAND_PATHS.contains(path);
                    boolean snapshot = PostMediaClientConfiguration.SNAPSHOT_PATH.equals(path);
                    boolean valid = (summary || command || snapshot)
                            && "POST".equals(exchange.getRequestMethod())
                            && ServiceRequestProof.verify(headers.getFirst(ServiceRequestProof.TOKEN),
                                    KEYS.getPublic(), signed, Clock.systemUTC()) != null
                            && headers.getFirst("Authorization") == null
                            && headers.getFirst("TX_XID") == null
                            && (command == (headers.getFirst("Idempotency-Key") != null));
                    int status = valid && !new String(body).contains("503") ? 200 : valid ? 503 : 401;
                    String success = summary
                            ? "[{\"id\":\"9007199254740993\",\"path\":\"/media/user/post/7/a.png\",\"mimeType\":\"image/png\",\"width\":320,\"height\":240}]"
                            : "{\"postId\":\"8\",\"operationId\":\"post:8:test\",\"state\":\"PREPARED\",\"media\":[]}";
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
        registry.add("spring.cloud.openfeign.client.config.postMediaClient.url",
                () -> "http://127.0.0.1:" + SERVER.getAddress().getPort());
        registry.add("ray.internal.caller", () -> "unused");
        registry.add("ray.internal.key-id", () -> "unused");
        registry.add("ray.internal.private-key", () -> "invalid-global-key");
        registry.add("ray.internal.post-media.caller", () -> "roamly-content");
        registry.add("ray.internal.post-media.key-id", () -> "content-post-media-v1");
        registry.add("ray.internal.post-media.private-key",
                () -> Base64.getEncoder().encodeToString(KEYS.getPrivate().getEncoded()));
    }

    @AfterAll static void stop() { SERVER.stop(0); EXECUTOR.shutdownNow(); }

    @Test
    void queryCarriesOnlySignedServiceContextAndStringIds() {
        var result = client.summaries(new PostMediaQuery(List.of("9")), "request-post-media", TRACE);
        assertEquals("9007199254740993", result.getFirst().id());
        assertEquals("/media/user/post/7/a.png", result.getFirst().path());
        assertEquals(320, result.getFirst().width());
    }

    @Test
    void unavailableQueryIsNotRetried() {
        int before = CALLS.get();
        assertEquals(503, assertThrows(FeignException.class,
                () -> client.summaries(new PostMediaQuery(List.of("503")), "request-failure", TRACE)).status());
        assertEquals(before + 1, CALLS.get());
    }

    @Test
    void prepareCommandBindsIdempotencyKeyAndBodyIntoSignature() {
        var result = client.prepare("post-prepare-event-1",
                new PostMediaBindingCommand("8", "7", List.of(), "post:8:test"),
                "request-post-prepare", TRACE);
        assertEquals("8", result.postId());
        assertEquals("PREPARED", result.state());
    }
}
