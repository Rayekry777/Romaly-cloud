package com.roamly.clients.finance;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.roamly.api.finance.RedemptionRecognitionCommand;
import com.roamly.api.finance.RedemptionReversalCommand;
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
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.cloud.openfeign.EnableFeignClients;
import org.springframework.context.annotation.Configuration;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** 验证trade以独立身份向finance发送带XID的核销金额命令。 */
@SpringBootTest(classes = FinanceRedemptionClientRuntimeTest.Config.class,
        webEnvironment = SpringBootTest.WebEnvironment.NONE)
class FinanceRedemptionClientRuntimeTest {
    @Configuration @EnableAutoConfiguration
    @EnableFeignClients(clients = FinanceRedemptionClient.class)
    static class Config {}

    static final String TRACE = "00-12345678901234567890123456789012-1234567890123456-01";
    static final String XID = "10.0.0.1:8091:401";
    static final KeyPair KEYS = keys();
    static final ExecutorService EXECUTOR = Executors.newCachedThreadPool();
    static final HttpServer SERVER = server();
    @Autowired FinanceRedemptionClient client;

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
                    var signed = new ServiceRequestProof.Request("roamly-finance", "roamly-trade",
                            exchange.getRequestMethod(), path, null,
                            headers.getFirst(ServiceRequestProof.REQUEST_ID), headers.getFirst("traceparent"),
                            null, headers.getFirst("TX_XID"), headers.getFirst("Idempotency-Key"), body);
                    boolean recognition = "/internal/v1/redemptions/recognitions".equals(path)
                            && "redemption-91".equals(headers.getFirst("Idempotency-Key"));
                    boolean reversal = "/internal/v1/redemptions/reversals".equals(path)
                            && "reversal:91".equals(headers.getFirst("Idempotency-Key"));
                    boolean valid = "POST".equals(exchange.getRequestMethod())
                            && (recognition || reversal)
                            && XID.equals(headers.getFirst("TX_XID"))
                            && headers.getFirst("Authorization") == null
                            && ServiceRequestProof.verify(headers.getFirst(ServiceRequestProof.TOKEN),
                                    KEYS.getPublic(), signed, Clock.systemUTC()) != null;
                    byte[] response = (reversal ? """
                            {"redemptionId":"91","reversedIncomeAmount":-299,
                             "returnedServiceFeeAmount":15,
                             "occurredAt":"2026-10-25T11:30:15"}
                            """ : """
                            {"redemptionId":"91","saleAmount":333,"merchantSubsidyAmount":33,
                             "platformDiscountAmount":20,"customerPaidAmount":279,
                             "serviceFeeBaseAmount":300,"serviceFeeRateBps":500,
                             "serviceFeeAmount":15,"estimatedIncomeAmount":284,
                             "occurredAt":"2026-10-25T10:30:15"}
                            """).getBytes(java.nio.charset.StandardCharsets.UTF_8);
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
        registry.add("spring.cloud.openfeign.client.config.financeRedemptionClient.url",
                () -> "http://127.0.0.1:" + SERVER.getAddress().getPort());
        registry.add("ray.internal.caller", () -> "roamly-trade");
        registry.add("ray.internal.key-id", () -> "unused");
        registry.add("ray.internal.private-key", () -> "invalid");
        registry.add("ray.internal.finance-redemption.caller", () -> "roamly-trade");
        registry.add("ray.internal.finance-redemption.key-id", () -> "trade-finance-redemption-v1");
        registry.add("ray.internal.finance-redemption.private-key",
                () -> Base64.getEncoder().encodeToString(KEYS.getPrivate().getEncoded()));
    }

    @AfterAll static void stop() { SERVER.stop(0); EXECUTOR.shutdownNow(); }

    @Test
    void signsRecognitionWithDedicatedContext() {
        LocalDateTime time = LocalDateTime.of(2026, 10, 25, 10, 30, 15);
        var command = new RedemptionRecognitionCommand("91", "71", "81", "10",
                3, 1, 1001L, 101L, 61L, 839L, time);

        var receipt = client.recognize("redemption-91", XID,
                "request-redemption-91", TRACE, command);

        assertEquals("91", receipt.redemptionId());
        assertEquals(284L, receipt.estimatedIncomeAmount());
    }

    @Test
    void signsReversalWithSameDedicatedScopeAndExactPath() {
        LocalDateTime time = LocalDateTime.of(2026, 10, 25, 11, 30, 15);
        var command = new RedemptionReversalCommand("91", "71", "81", "10", time);

        var receipt = client.reverse("reversal:91", XID,
                "request-reversal-91", TRACE, command);

        assertEquals("91", receipt.redemptionId());
        assertEquals(-299L, receipt.reversedIncomeAmount());
        assertEquals(15L, receipt.returnedServiceFeeAmount());
    }
}
