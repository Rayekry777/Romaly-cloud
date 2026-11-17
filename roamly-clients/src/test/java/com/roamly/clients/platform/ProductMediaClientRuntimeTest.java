package com.roamly.clients.platform;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

import com.roamly.infrastructure.security.ServiceRequestProof;
import com.roamly.api.platform.VoucherMediaQuery;
import com.roamly.api.platform.VoucherMediaBindingCommand;
import com.roamly.api.platform.VoucherMediaCopyCommand;
import com.sun.net.httpserver.HttpServer;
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

@SpringBootTest(classes = ProductMediaClientRuntimeTest.Config.class,
        webEnvironment = SpringBootTest.WebEnvironment.NONE)
class ProductMediaClientRuntimeTest {
    @Configuration @EnableAutoConfiguration
    @EnableFeignClients(clients = ProductMediaClient.class)
    static class Config {}

    static final String TRACE = "00-12345678901234567890123456789012-1234567890123456-01";
    static final KeyPair KEYS = keys();
    static final AtomicInteger CALLS = new AtomicInteger();
    static final ExecutorService EXECUTOR = Executors.newCachedThreadPool();
    static final HttpServer SERVER = server();

    @Autowired ProductMediaClient client;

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
                    String idempotencyKey = headers.getFirst("Idempotency-Key");
                    var signed = new ServiceRequestProof.Request("roamly-platform",
                            headers.getFirst(ServiceRequestProof.CALLER), exchange.getRequestMethod(), path, null,
                            headers.getFirst(ServiceRequestProof.REQUEST_ID), headers.getFirst("traceparent"),
                            null, null, idempotencyKey, body);
                    boolean content = path.matches("/internal/v1/business-media/voucher-products/[1-9][0-9]*/media/[1-9][0-9]*/content")
                            && "GET".equals(exchange.getRequestMethod()) && body.length == 0;
                    boolean summaries = path.matches("/internal/v1/business-media/voucher-products/[1-9][0-9]*/summaries")
                            && "POST".equals(exchange.getRequestMethod()) && body.length > 0;
                    boolean command = (path.equals("/internal/v1/voucher-media/binding-preparations")
                            || path.equals("/internal/v1/voucher-media/copies"))
                            && "POST".equals(exchange.getRequestMethod()) && body.length > 0
                            && idempotencyKey != null;
                    boolean valid = (content || summaries || command)
                            && headers.getFirst("Authorization") == null
                            && headers.getFirst("TX_XID") == null
                            && (command || idempotencyKey == null)
                            && ServiceRequestProof.verify(headers.getFirst(ServiceRequestProof.TOKEN),
                                    KEYS.getPublic(), signed, Clock.systemUTC()) != null;
                    byte[] response = command
                            ? "{\"productId\":\"20\",\"operationId\":\"operation-12345678\",\"state\":\"PREPARED\",\"cover\":null,\"details\":[]}"
                                    .getBytes(java.nio.charset.StandardCharsets.UTF_8)
                            : summaries
                                    ? "{\"cover\":null,\"details\":[]}".getBytes(java.nio.charset.StandardCharsets.UTF_8)
                                    : new byte[] {1, 2, 3};
                    exchange.getResponseHeaders().set("Content-Type", content ? "image/png" : "application/json");
                    if (content) exchange.getResponseHeaders().set(
                            "Content-Disposition", "inline; filename=cover.png");
                    exchange.sendResponseHeaders(valid ? 200 : 401, response.length);
                    exchange.getResponseBody().write(response);
                } finally { exchange.close(); }
            });
            server.start();
            return server;
        } catch (Exception exception) { throw new IllegalStateException(exception); }
    }

    @DynamicPropertySource static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.cloud.openfeign.client.config.productMediaClient.url",
                () -> "http://127.0.0.1:" + SERVER.getAddress().getPort());
        registry.add("ray.internal.product-media.caller", () -> "roamly-product");
        registry.add("ray.internal.product-media.key-id", () -> "product-media-v1");
        registry.add("ray.internal.product-media.private-key",
                () -> Base64.getEncoder().encodeToString(KEYS.getPrivate().getEncoded()));
    }

    @AfterAll static void stop() { SERVER.stop(0); EXECUTOR.shutdownNow(); }

    @Test void sendsOneSignedGetAndPreservesBinaryMetadata() {
        int before = CALLS.get();
        var result = client.content("20", "9", "request-product-media", TRACE);
        assertEquals(before + 1, CALLS.get());
        assertEquals("image/png", result.getHeaders().getContentType().toString());
        assertEquals("cover.png", result.getHeaders().getContentDisposition().getFilename());
        assertArrayEquals(new byte[] {1, 2, 3}, result.getBody());
    }

    @Test void sendsOneBodyBoundSignedSummaryQuery() {
        int before = CALLS.get();
        var result = client.summaries("20", new VoucherMediaQuery(null, java.util.List.of()),
                "request-product-summary", TRACE);
        assertEquals(before + 1, CALLS.get());
        assertEquals(java.util.List.of(), result.details());
    }

    @Test void sendsIdempotencyBoundVoucherMediaPrepare() {
        int before = CALLS.get();
        var result = client.prepare("prepare-12345678",
                new VoucherMediaBindingCommand("20", "7", null, java.util.List.of(),
                        "operation-12345678"),
                "request-product-prepare", TRACE);
        assertEquals(before + 1, CALLS.get());
        assertEquals("PREPARED", result.state());
        assertEquals("20", result.productId());
    }

    @Test void sendsIdempotencyBoundVoucherMediaCopy() {
        int before = CALLS.get();
        var result = client.copy("voucher-copy-21",
                new VoucherMediaCopyCommand("20", "21", "7", null, java.util.List.of(),
                        "voucher-copy-21"),
                "request-product-copy", TRACE);
        assertEquals(before + 1, CALLS.get());
        assertEquals("PREPARED", result.state());
        assertEquals("20", result.productId());
    }
}
