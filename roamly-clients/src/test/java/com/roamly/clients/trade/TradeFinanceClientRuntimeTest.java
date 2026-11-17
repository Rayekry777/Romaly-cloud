package com.roamly.clients.trade;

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

/** 验证finance使用独立只读身份签名精确的trade门店日汇总请求。 */
@SpringBootTest(classes = TradeFinanceClientRuntimeTest.Config.class,
        webEnvironment = SpringBootTest.WebEnvironment.NONE)
class TradeFinanceClientRuntimeTest {
    @Configuration @EnableAutoConfiguration
    @EnableFeignClients(clients = TradeFinanceClient.class)
    static class Config {}

    static final String TRACE = "00-12345678901234567890123456789012-1234567890123456-01";
    static final KeyPair KEYS = keys();
    static final ExecutorService EXECUTOR = Executors.newCachedThreadPool();
    static final HttpServer SERVER = server();
    @Autowired TradeFinanceClient client;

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
                    var headers = exchange.getRequestHeaders();
                    String path = exchange.getRequestURI().getRawPath();
                    var signed = new ServiceRequestProof.Request("roamly-trade", "roamly-finance",
                            exchange.getRequestMethod(), path, null,
                            headers.getFirst(ServiceRequestProof.REQUEST_ID),
                            headers.getFirst("traceparent"), null, null, null, null);
                    boolean valid = "GET".equals(exchange.getRequestMethod())
                            && path.equals("/internal/v1/finance/shops/31/days/2026-10-27/redemptions")
                            && exchange.getRequestURI().getRawQuery() == null
                            && headers.getFirst("Authorization") == null
                            && ServiceRequestProof.verify(headers.getFirst(ServiceRequestProof.TOKEN),
                                    KEYS.getPublic(), signed, Clock.systemUTC()) != null;
                    byte[] response = """
                            {"redeemedVoucherCount":2,"redemptionCount":3,"saleAmount":1200,
                             "merchantSubsidyAmount":100,"platformSubsidyAmount":80,
                             "customerPaidAmount":900,"serviceFeeAmount":55,
                             "estimatedIncomeAmount":1025}
                            """.getBytes(java.nio.charset.StandardCharsets.UTF_8);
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
        registry.add("spring.cloud.openfeign.client.config.tradeFinanceClient.url",
                () -> "http://127.0.0.1:" + SERVER.getAddress().getPort());
        registry.add("ray.internal.trade-finance.caller", () -> "roamly-finance");
        registry.add("ray.internal.trade-finance.key-id", () -> "finance-trade-summary-v1");
        registry.add("ray.internal.trade-finance.private-key",
                () -> Base64.getEncoder().encodeToString(KEYS.getPrivate().getEncoded()));
    }

    @AfterAll static void stop() { SERVER.stop(0); EXECUTOR.shutdownNow(); }

    @Test
    void signsExactDailySummaryQuery() {
        var result = client.dailyRedemptions("31", "2026-10-27",
                "request-finance-31", TRACE);

        assertEquals(2L, result.redeemedVoucherCount());
        assertEquals(3L, result.redemptionCount());
        assertEquals(1025L, result.estimatedIncomeAmount());
    }
}
