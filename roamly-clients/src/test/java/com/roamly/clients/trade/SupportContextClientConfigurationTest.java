package com.roamly.clients.trade;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.roamly.infrastructure.security.ServiceRequestProof;
import feign.RequestInterceptor;
import feign.RequestTemplate;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.time.Clock;
import java.util.Base64;
import org.junit.jupiter.api.Test;

class SupportContextClientConfigurationTest {
    private static final String TRACE =
            "00-12345678901234567890123456789012-1234567890123456-01";

    @Test
    void signsTradeContextBodyAndRejectsOtherPath() throws Exception {
        KeyPair keys = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        RequestInterceptor interceptor = new SupportTradeContextClientConfiguration()
                .supportTradeContextSigner("roamly-support", "support-trade-context-v1",
                        encoded(keys.getPrivate().getEncoded()));
        String consumerPath = "/internal/v1/support/consumer-trade-context";
        RequestTemplate consumer = template(
                consumerPath, "{\"userId\":\"7\",\"orderId\":\"71\"}");
        String merchantPath = "/internal/v1/support/merchant-trade-context";
        RequestTemplate merchant = template(
                merchantPath, "{\"shopId\":\"9\",\"orderId\":\"71\"}");

        interceptor.apply(consumer);
        interceptor.apply(merchant);

        verify(consumer, keys, "roamly-trade", consumerPath);
        verify(merchant, keys, "roamly-trade", merchantPath);
        assertThrows(IllegalArgumentException.class,
                () -> interceptor.apply(template("/internal/v1/refunds/reservations", "{}")));
    }

    @Test
    void signsFinanceContextBodyAndRejectsExternalAuthorization() throws Exception {
        KeyPair keys = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        RequestInterceptor interceptor = new SupportRefundContextClientConfiguration()
                .supportRefundContextSigner("roamly-support", "support-finance-context-v1",
                        encoded(keys.getPrivate().getEncoded()));
        String consumerPath = "/internal/v1/support/consumer-refund-context";
        RequestTemplate consumer = template(
                consumerPath, "{\"userId\":\"7\",\"refundId\":\"101\"}");
        String merchantPath = "/internal/v1/support/merchant-refund-context";
        RequestTemplate merchant = template(
                merchantPath, "{\"shopId\":\"9\",\"refundId\":\"101\"}");

        interceptor.apply(consumer);
        interceptor.apply(merchant);

        verify(consumer, keys, "roamly-finance", consumerPath);
        verify(merchant, keys, "roamly-finance", merchantPath);
        RequestTemplate external = template(merchantPath, "{}");
        external.header("Authorization", "Bearer external");
        assertThrows(IllegalArgumentException.class, () -> interceptor.apply(external));
        assertThrows(IllegalArgumentException.class,
                () -> interceptor.apply(template("/internal/v1/refunds/101", "{}")));
    }

    private RequestTemplate template(String path, String body) {
        RequestTemplate template = new RequestTemplate();
        template.method("POST");
        template.uri(path);
        template.header(ServiceRequestProof.REQUEST_ID, "request-support-context");
        template.header("traceparent", TRACE);
        template.body(body.getBytes(StandardCharsets.UTF_8), StandardCharsets.UTF_8);
        return template;
    }

    private void verify(RequestTemplate template, KeyPair keys, String audience, String path) {
        assertEquals("roamly-support",
                template.headers().get(ServiceRequestProof.CALLER).iterator().next());
        String token = template.headers().get(ServiceRequestProof.TOKEN).iterator().next();
        assertNotNull(ServiceRequestProof.verify(token, keys.getPublic(),
                new ServiceRequestProof.Request(audience, "roamly-support", "POST", path,
                        null, "request-support-context", TRACE, null, null, null,
                        template.body()), Clock.systemUTC()));
    }

    private String encoded(byte[] value) {
        return Base64.getEncoder().encodeToString(value);
    }
}
