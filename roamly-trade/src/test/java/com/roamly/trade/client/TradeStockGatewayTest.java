package com.roamly.trade.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.api.trace.TraceFlags;
import io.opentelemetry.api.trace.TraceState;
import io.opentelemetry.context.Context;
import org.junit.jupiter.api.Test;

class TradeStockGatewayTest {
    @Test void cancellationOnlyMapsExplicitMissingProductToOriginalStockFailure() {
        var products = org.mockito.Mockito.mock(com.roamly.clients.product.ProductTradeClient.class);
        var gateway = new TradeStockGateway(products);
        for (String code : new String[]{"VOUCHER_PRODUCT_NOT_FOUND", "RESOURCE_NOT_FOUND"}) {
            var request = feign.Request.create(feign.Request.HttpMethod.POST, "http://product/internal/test",
                    java.util.Map.of(), null, java.nio.charset.StandardCharsets.UTF_8, null);
            var failure = feign.FeignException.errorStatus("restore", feign.Response.builder().status(404)
                    .reason("test").request(request).body("{\"code\":\"" + code + "\"}", java.nio.charset.StandardCharsets.UTF_8).build());
            org.mockito.Mockito.doThrow(failure).when(products).restore(org.mockito.ArgumentMatchers.eq("2"),
                    org.mockito.ArgumentMatchers.eq("key"), org.mockito.ArgumentMatchers.any(),
                    org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.any());
            var error = org.junit.jupiter.api.Assertions.assertThrows(com.roamly.trade.exception.BusinessException.class,
                    () -> gateway.restoreCanceled(2L, 1, "key"));
            assertEquals(code.equals("VOUCHER_PRODUCT_NOT_FOUND") ? "ORDER_STOCK_RESTORE_FAILED" : "PRODUCT_AUTHORITY_UNAVAILABLE", error.code());
            assertEquals(503, org.junit.jupiter.api.Assertions.assertThrows(com.roamly.trade.exception.BusinessException.class,
                    () -> gateway.restore(2L, 1, "key")).status());
        }
    }
    @Test
    void usesActiveJobTraceIdentityForSignedFeignRequest() {
        SpanContext spanContext = SpanContext.create(
                "12345678901234567890123456789012", "abcdefabcdefabcd",
                TraceFlags.getSampled(), TraceState.getDefault());
        try (var ignored = Context.current().with(Span.wrap(spanContext)).makeCurrent()) {
            assertEquals("00-12345678901234567890123456789012-abcdefabcdefabcd-01",
                    TradeStockGateway.traceparent());
        }
    }

    @Test
    void createsValidTraceparentOutsideObservedJob() {
        assertTrue(TradeStockGateway.traceparent().matches(
                "00-(?!0{32}-)[a-f0-9]{32}-(?!0{16}-)[a-f0-9]{16}-0[01]"));
    }
}
