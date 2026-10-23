package com.roamly.trade;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.api.trace.TraceFlags;
import io.opentelemetry.api.trace.TraceState;
import io.opentelemetry.context.Context;
import org.junit.jupiter.api.Test;

class TradeStockGatewayTest {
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
