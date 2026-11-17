package com.roamly.clients.finance;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import com.roamly.api.finance.PaymentCaptureCommand;
import com.roamly.infrastructure.security.ServiceRequestProof;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.time.Clock;
import java.time.LocalDateTime;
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

/** 验证trade对finance只发送签名只读解析和带XID的支付命令。 */
@SpringBootTest(classes = FinancePaymentClientRuntimeTest.Config.class,
        webEnvironment = SpringBootTest.WebEnvironment.NONE)
class FinancePaymentClientRuntimeTest {
    @Configuration @EnableAutoConfiguration
    @EnableFeignClients(clients = FinancePaymentClient.class)
    static class Config {}

    static final String TRACE = "00-12345678901234567890123456789012-1234567890123456-01";
    static final String KEY = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
    static final KeyPair KEYS = keys();
    static final AtomicInteger CALLS = new AtomicInteger();
    static final ExecutorService EXECUTOR = Executors.newCachedThreadPool();
    static final HttpServer SERVER = server();
    @Autowired FinancePaymentClient client;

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
                    String key = headers.getFirst("Idempotency-Key");
                    String xid = headers.getFirst("TX_XID");
                    var signed = new ServiceRequestProof.Request("roamly-finance", "roamly-trade",
                            exchange.getRequestMethod(), path, null,
                            headers.getFirst(ServiceRequestProof.REQUEST_ID), headers.getFirst("traceparent"),
                            null, xid, key, body);
                    boolean read = "GET".equals(exchange.getRequestMethod())
                            && path.endsWith("/resolutions/" + KEY) && body.length == 0
                            && key == null && (xid == null || "10.0.0.1:8091:12345".equals(xid));
                    boolean command = "POST".equals(exchange.getRequestMethod())
                            && path.equals("/internal/v1/payments/captures") && body.length > 0
                            && "payment-command-31".equals(key)
                            && "10.0.0.1:8091:12345".equals(xid);
                    boolean valid = (read || command) && headers.getFirst("Authorization") == null
                            && ServiceRequestProof.verify(headers.getFirst(ServiceRequestProof.TOKEN),
                                    KEYS.getPublic(), signed, Clock.systemUTC()) != null;
                    byte[] response = (read
                            ? "{\"resolved\":false,\"payment\":null}"
                            : "{\"transactionId\":\"901\",\"orderId\":\"31\",\"provider\":\"MOCK\",\"status\":\"SUCCEEDED\",\"amount\":9900,\"occurredAt\":\"2026-10-25T10:30:15\"}")
                            .getBytes(java.nio.charset.StandardCharsets.UTF_8);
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
        registry.add("spring.cloud.openfeign.client.config.financePaymentClient.url",
                () -> "http://127.0.0.1:" + SERVER.getAddress().getPort());
        registry.add("ray.internal.caller", () -> "roamly-trade");
        registry.add("ray.internal.key-id", () -> "unused");
        registry.add("ray.internal.private-key", () -> "invalid");
        registry.add("ray.internal.finance-payment.caller", () -> "roamly-trade");
        registry.add("ray.internal.finance-payment.key-id", () -> "trade-finance-v1");
        registry.add("ray.internal.finance-payment.private-key",
                () -> Base64.getEncoder().encodeToString(KEYS.getPrivate().getEncoded()));
    }

    @AfterAll static void stop() { SERVER.stop(0); EXECUTOR.shutdownNow(); }

    @Test
    void signsResolutionAndCaptureWithSeparatedContexts() {
        int before = CALLS.get();
        assertFalse(client.resolve("31", KEY, null, "request-resolution-31", TRACE).resolved());
        assertFalse(client.resolve("31", KEY, "10.0.0.1:8091:12345",
                "request-resolution-31-global", TRACE).resolved());
        var command = new PaymentCaptureCommand("31", "7", "4", 9900L, "MOCK",
                "MOCK_SUCCESS", LocalDateTime.of(2026, 10, 25, 10, 30, 15));
        assertEquals("SUCCEEDED", client.capture("payment-command-31", "10.0.0.1:8091:12345",
                "request-capture-31", TRACE, command).status());
        assertEquals(before + 3, CALLS.get());
    }
}
