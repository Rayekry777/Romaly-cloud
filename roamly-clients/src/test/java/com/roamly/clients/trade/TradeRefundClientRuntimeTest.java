package com.roamly.clients.trade;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.roamly.api.trade.RefundReservationCommand;
import com.roamly.api.trade.ManagedRefundReservationCommand;
import com.roamly.api.trade.RefundDecisionCommand;
import com.roamly.api.trade.RefundDecisionVoucher;
import com.roamly.api.trade.RefundExecutionResultCommand;
import com.roamly.infrastructure.security.ServiceRequestProof;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.Base64;
import java.util.List;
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

/** 验证finance以独立身份向trade发送带XID、幂等键和正文签名的退款预占命令。 */
@SpringBootTest(classes = TradeRefundClientRuntimeTest.Config.class,
        webEnvironment = SpringBootTest.WebEnvironment.NONE)
class TradeRefundClientRuntimeTest {
    @Configuration @EnableAutoConfiguration
    @EnableFeignClients(clients = {TradeRefundClient.class, TradeManagedRefundClient.class})
    static class Config {}

    static final String TRACE = "00-12345678901234567890123456789012-1234567890123456-01";
    static final String XID = "192.168.126.129:8091:501";
    static final KeyPair KEYS = keys();
    static final ExecutorService EXECUTOR = Executors.newCachedThreadPool();
    static final HttpServer SERVER = server();
    @Autowired TradeRefundClient client;
    @Autowired TradeManagedRefundClient managedClient;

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
                    var signed = new ServiceRequestProof.Request("roamly-trade", "roamly-finance",
                            exchange.getRequestMethod(), path, null,
                            headers.getFirst(ServiceRequestProof.REQUEST_ID),
                            headers.getFirst("traceparent"), null, headers.getFirst("TX_XID"),
                            headers.getFirst("Idempotency-Key"), body);
                    boolean reservation = "/internal/v1/refunds/reservations".equals(path)
                            && "refund-key-001".equals(headers.getFirst("Idempotency-Key"));
                    boolean managed = "/internal/v1/refunds/managed-reservations".equals(path)
                            && "managed-key-001".equals(headers.getFirst("Idempotency-Key"));
                    boolean decision = "/internal/v1/refunds/decisions".equals(path)
                            && "decision-key-001".equals(headers.getFirst("Idempotency-Key"));
                    boolean result = "/internal/v1/refunds/results".equals(path)
                            && "result-key-001".equals(headers.getFirst("Idempotency-Key"));
                    boolean valid = "POST".equals(exchange.getRequestMethod())
                            && (reservation || managed || decision || result)
                            && XID.equals(headers.getFirst("TX_XID"))
                            && headers.getFirst("Authorization") == null
                            && ServiceRequestProof.verify(headers.getFirst(ServiceRequestProof.TOKEN),
                                    KEYS.getPublic(), signed, Clock.systemUTC()) != null;
                    byte[] response = (result ? """
                            {"refundId":"91","orderId":"71","result":"SUCCEEDED",
                             "orderAfterSaleStatus":"PARTIALLY_REFUNDED","fullyRefunded":false}
                            """ : decision ? """
                            {"refundId":"91","orderId":"71","decision":"REJECTED",
                             "orderAfterSaleStatus":"REJECTED"}
                            """ : """
                            {"refundId":"91","orderId":"71","userId":"7","shopId":"10",
                             "productTitle":"双人餐","amount":601,"decisionStatus":"AUTO_APPROVED",
                             "items":[{"voucherId":"81","sequenceNo":1,"redeemed":false,
                               "saleAmount":500,"customerPaidAmount":300,"platformSubsidyAmount":30,
                               "merchantSubsidyAmount":20,"serviceFeeAmount":0,
                               "refundableAmount":300,"reversedIncomeAmount":0,
                               "refundedServiceFeeAmount":0}]}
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
        registry.add("spring.cloud.openfeign.client.config.tradeRefundClient.url",
                () -> "http://127.0.0.1:" + SERVER.getAddress().getPort());
        registry.add("ray.internal.trade-refund.caller", () -> "roamly-finance");
        registry.add("ray.internal.trade-refund.key-id", () -> "finance-trade-refund-v1");
        registry.add("ray.internal.trade-refund.private-key",
                () -> Base64.getEncoder().encodeToString(KEYS.getPrivate().getEncoded()));
        registry.add("spring.cloud.openfeign.client.config.tradeManagedRefundClient.url",
                () -> "http://127.0.0.1:" + SERVER.getAddress().getPort());
        registry.add("ray.internal.trade-managed-refund.caller", () -> "roamly-finance");
        registry.add("ray.internal.trade-managed-refund.key-id",
                () -> "finance-trade-managed-refund-v1");
        registry.add("ray.internal.trade-managed-refund.private-key",
                () -> Base64.getEncoder().encodeToString(KEYS.getPrivate().getEncoded()));
    }

    @AfterAll static void stop() { SERVER.stop(0); EXECUTOR.shutdownNow(); }

    @Test
    void signsExactReservationCommand() {
        var command = new RefundReservationCommand("91", "7", "71",
                List.of("81"), LocalDateTime.of(2026, 10, 25, 12, 0));

        var receipt = client.reserve("refund-key-001", XID,
                "request-refund-91", TRACE, command);

        assertEquals("91", receipt.refundId());
        assertEquals(601L, receipt.amount());
        assertEquals("81", receipt.items().getFirst().voucherId());
    }

    @Test
    void signsExactManagedReservationCommandWithIndependentClient() {
        var command = new ManagedRefundReservationCommand("91", "MERCHANT", "51", "71",
                "10", List.of("81"), List.of(),
                LocalDateTime.of(2026, 10, 25, 12, 0));

        var receipt = managedClient.reserve("managed-key-001", XID,
                "request-managed-refund-91", TRACE, command);

        assertEquals("91", receipt.refundId());
        assertEquals(601L, receipt.amount());
    }

    @Test
    void signsExactDecisionCommand() {
        var command = new RefundDecisionCommand("91", "71", "REJECTED",
                List.of(new RefundDecisionVoucher("81", false)), true,
                LocalDateTime.of(2026, 10, 25, 12, 0));

        var receipt = client.decide("decision-key-001", XID,
                "request-decision-91", TRACE, command);

        assertEquals("91", receipt.refundId());
        assertEquals("REJECTED", receipt.decision());
        assertEquals("REJECTED", receipt.orderAfterSaleStatus());
    }

    @Test
    void signsExactExecutionResultCommand() {
        var command = new RefundExecutionResultCommand("91", "71", "SUCCEEDED",
                List.of("81"), LocalDateTime.of(2026, 10, 27, 12, 0));

        var receipt = client.applyResult("result-key-001", XID,
                "request-result-91", TRACE, command);

        assertEquals("91", receipt.refundId());
        assertEquals("SUCCEEDED", receipt.result());
        assertEquals("PARTIALLY_REFUNDED", receipt.orderAfterSaleStatus());
    }
}
