package com.roamly.clients.finance;

import static org.junit.jupiter.api.Assertions.*;
import com.roamly.api.finance.RedemptionFinancialContextQuery;
import com.roamly.api.finance.RedemptionFinancialReference;
import com.roamly.infrastructure.security.ServiceRequestProof;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.security.*;
import java.time.Clock;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.cloud.openfeign.EnableFeignClients;
import org.springframework.context.annotation.Configuration;
import org.springframework.test.context.*;

@SpringBootTest(classes = FinanceRedemptionReadClientRuntimeTest.Config.class,webEnvironment = SpringBootTest.WebEnvironment.NONE)
class FinanceRedemptionReadClientRuntimeTest {
    @Configuration @EnableAutoConfiguration @EnableFeignClients(clients = FinanceRedemptionReadClient.class) static class Config {}
    static final KeyPair KEYS = keys();
    static final HttpServer SERVER = server();
    @Autowired FinanceRedemptionReadClient client;
    static KeyPair keys() {
        try { return KeyPairGenerator.getInstance("Ed25519").generateKeyPair(); }
        catch (Exception e) { throw new IllegalStateException(e); }
    }
    static HttpServer server() {
        try {
            var server = HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
            server.createContext("/",exchange -> {
                try {
                    byte[] body = exchange.getRequestBody().readAllBytes(); var headers = exchange.getRequestHeaders();
                    var signed = new ServiceRequestProof.Request("roamly-finance","roamly-trade","POST",exchange.getRequestURI().getRawPath(),null,
                            headers.getFirst(ServiceRequestProof.REQUEST_ID),headers.getFirst("traceparent"),null,null,null,body);
                    boolean valid = exchange.getRequestURI().getRawPath().equals("/internal/v1/redemptions/financial-contexts")
                            && headers.getFirst("Authorization")==null && headers.getFirst("TX_XID")==null && headers.getFirst("Idempotency-Key")==null
                            && ServiceRequestProof.verify(headers.getFirst(ServiceRequestProof.TOKEN),KEYS.getPublic(),signed,Clock.systemUTC())!=null;
                    byte[] response = ("malformed".equals(headers.getFirst(ServiceRequestProof.REQUEST_ID))
                            ? "[{\"redemptionId\":\"1\",\"voucherId\":\"2\"}]"
                            : "[{\"redemptionId\":\"9007199254740993\",\"voucherId\":\"2\",\"latestRefundId\":null,\"latestRefunded\":false,\"latestRefundActive\":false,\"anyRefundSucceeded\":true,\"settled\":false}]")
                            .getBytes(java.nio.charset.StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().set("Content-Type","application/json"); exchange.sendResponseHeaders(valid?200:401,response.length);
                    exchange.getResponseBody().write(response);
                } finally { exchange.close(); }
            }); server.start(); return server;
        } catch (Exception e) { throw new IllegalStateException(e); }
    }
    @DynamicPropertySource static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.cloud.openfeign.client.config.financeRedemptionReadClient.url",() -> "http://127.0.0.1:"+SERVER.getAddress().getPort());
        registry.add("ray.internal.finance-redemption-read.caller",() -> "roamly-trade");
        registry.add("ray.internal.finance-redemption-read.key-id",() -> "read-v1");
        registry.add("ray.internal.finance-redemption-read.private-key",() -> Base64.getEncoder().encodeToString(KEYS.getPrivate().getEncoded()));
    }
    @AfterAll static void stop() { SERVER.stop(0); }
    @Test void signsRealFeignBodyAndDecodesMinimalContextWithoutLossOfIdPrecision() {
        var result = client.query("query-test","00-12345678901234567890123456789012-1234567890123456-01",
                new RedemptionFinancialContextQuery(List.of(new RedemptionFinancialReference("9007199254740993","2"))));
        assertEquals("9007199254740993",result.getFirst().redemptionId()); assertTrue(result.getFirst().anyRefundSucceeded());
        assertFalse(result.getFirst().latestRefunded()); assertNull(result.getFirst().latestRefundId());
    }
    @Test void readSignerRejectsWritePathsAndExternalOrTransactionCredentials() {
        var signer = new FinanceRedemptionReadClientConfiguration().financeRedemptionReadSigner("roamly-trade","read-v1",
                Base64.getEncoder().encodeToString(KEYS.getPrivate().getEncoded()));
        for (String variant : List.of("path","Authorization","TX_XID","Idempotency-Key")) {
            var template = new feign.RequestTemplate(); template.method("POST");
            template.uri(variant.equals("path")?"/internal/v1/redemptions/reversals":"/internal/v1/redemptions/financial-contexts");
            template.body("{}");
            template.header(ServiceRequestProof.REQUEST_ID,"read-test");
            template.header("traceparent","00-12345678901234567890123456789012-1234567890123456-01");
            if (!variant.equals("path")) template.header(variant,"unexpected");
            assertThrows(IllegalArgumentException.class,() -> signer.apply(template));
        }
    }
    @Test void missingAuthoritativeFlagsFailDecodingInsteadOfDefaultingToFalse() {
        assertThrows(feign.FeignException.class,() -> client.query("malformed","00-12345678901234567890123456789012-1234567890123456-01",
                new RedemptionFinancialContextQuery(List.of(new RedemptionFinancialReference("1","2")))));
    }
}
