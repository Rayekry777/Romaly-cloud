package com.roamly.clients.product;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.roamly.api.product.ProductGlobalOutcomeCommand;
import com.roamly.api.product.ProductQuantityCommand;
import com.roamly.infrastructure.security.ServiceRequestProof;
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

/** 验证trade客户端发送严格限域、正文绑定的product内部请求。 */
@SpringBootTest(classes = ProductTradeClientRuntimeTest.Config.class,
        webEnvironment = SpringBootTest.WebEnvironment.NONE)
class ProductTradeClientRuntimeTest {
    @Configuration @EnableAutoConfiguration
    @EnableFeignClients(clients = ProductTradeClient.class)
    static class Config {}

    static final String TRACE = "00-12345678901234567890123456789012-1234567890123456-01";
    static final KeyPair KEYS = keys();
    static final AtomicInteger CALLS = new AtomicInteger();
    static final ExecutorService EXECUTOR = Executors.newCachedThreadPool();
    static final HttpServer SERVER = server();
    @Autowired ProductTradeClient client;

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
                    var signed = new ServiceRequestProof.Request("roamly-product", "roamly-trade",
                            exchange.getRequestMethod(), path, null,
                            headers.getFirst(ServiceRequestProof.REQUEST_ID), headers.getFirst("traceparent"),
                            null, xid, key, body);
                    boolean read = "GET".equals(exchange.getRequestMethod())
                            && (path.matches("/internal/v1/products/31/(?:(purchase|redemption)-snapshot|order-summary)")
                                || path.equals("/internal/v1/products/order-presentations/31-32"))
                            && body.length == 0 && key == null;
                    boolean command = "POST".equals(exchange.getRequestMethod())
                            && (path.matches("/internal/v1/products/31/(stock-reservations|stock-restorations|sales-confirmations)")
                                || path.equals("/internal/v1/products/outbox/global-commits"))
                            && body.length > 0 && key != null;
                    boolean valid = (read || command) && headers.getFirst("Authorization") == null
                            && (read ? xid == null : xid == null || xid.equals("10.0.0.1:8091:12345"))
                            && ServiceRequestProof.verify(headers.getFirst(ServiceRequestProof.TOKEN),
                                    KEYS.getPublic(), signed, Clock.systemUTC()) != null;
                    byte[] response = (path.contains("/order-presentations/")
                            ? "[{\"productId\":\"31\",\"productType\":\"CASH\",\"productTypeLabel\":\"代金券\",\"cover\":\"/v1/voucher-products/31/media/9/content\"}]"
                            : path.endsWith("/order-summary")
                            ? "{\"id\":\"31\",\"shopId\":\"10\",\"title\":\"当前商品\",\"status\":\"OFF_SALE\"}"
                            : path.endsWith("/redemption-snapshot")
                            ? "{\"productId\":\"31\",\"shopId\":\"10\",\"title\":\"套餐\",\"productType\":\"CASH\",\"productTypeLabel\":\"代金券\",\"benefitText\":\"面值 10.00 元\",\"validityText\":\"购买后 30 天内有效\",\"usageRules\":\"不可叠加\"}"
                            : read
                            ? "{\"productId\":\"31\",\"shopId\":\"10\",\"productType\":\"CASH\",\"title\":\"套餐\",\"priceAmount\":500,\"merchantSubsidyAmount\":20,\"platformDiscountAmount\":30,\"totalUseCount\":1,\"purchaseLimit\":3,\"availableStock\":8,\"reviewStatus\":\"APPROVED\",\"saleStatus\":\"ON_SALE\",\"validityType\":\"RELATIVE\",\"validDays\":30,\"version\":4}"
                            : "{\"productId\":\"31\",\"quantity\":2,\"availableStock\":6,\"soldCount\":2,\"saleStatus\":\"ON_SALE\",\"version\":5}")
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
        registry.add("spring.cloud.openfeign.client.config.productTradeClient.url",
                () -> "http://127.0.0.1:" + SERVER.getAddress().getPort());
        registry.add("ray.internal.caller", () -> "roamly-trade");
        registry.add("ray.internal.key-id", () -> "unused");
        registry.add("ray.internal.private-key", () -> "invalid");
        registry.add("ray.internal.product-trade.caller", () -> "roamly-trade");
        registry.add("ray.internal.product-trade.key-id", () -> "trade-product-v1");
        registry.add("ray.internal.product-trade.private-key",
                () -> Base64.getEncoder().encodeToString(KEYS.getPrivate().getEncoded()));
    }

    @AfterAll static void stop() { SERVER.stop(0); EXECUTOR.shutdownNow(); }

    @Test
    void signsReadAndAllThreeIdempotentCommands() {
        int before = CALLS.get();
        assertEquals("31", client.snapshot("31", "request-snapshot-31", TRACE).productId());
        assertEquals("代金券", client.redemptionSnapshot(
                "31", "request-redemption-31", TRACE).productTypeLabel());
        var command = new ProductQuantityCommand(2);
        assertEquals(6, client.reserve("31", "reserve-order-31", "10.0.0.1:8091:12345",
                "request-reserve-31", TRACE,
                command).availableStock());
        client.restore("31", "restore-order-31", null, "request-restore-31", TRACE, command);
        client.confirmSold("31", "confirm-order-31", null, "request-confirm-31", TRACE, command);
        assertEquals("31", client.orderSummary("31", "request-order-31", TRACE).id());
        assertEquals("31", client.orderPresentations("31-32", "request-order-batch", TRACE).getFirst().productId());
        client.confirmGlobalCommit("product-global-commit-31", "request-global-commit-31", TRACE,
                new ProductGlobalOutcomeCommand("10.0.0.1:8091:12345"));
        assertEquals(before + 8, CALLS.get());
    }
}
