package com.roamly.infrastructure.observability;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanBuilder;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.api.trace.Tracer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class XxlJobTraceTest {
    private final OpenTelemetry telemetry = mock(OpenTelemetry.class);
    private final Tracer tracer = mock(Tracer.class);
    private final SpanBuilder builder = mock(SpanBuilder.class);
    private final Span span = mock(Span.class);

    @BeforeEach
    void setUp() {
        when(telemetry.getTracer("com.roamly.infrastructure.observability")).thenReturn(tracer);
        when(tracer.spanBuilder("execute sampleJob")).thenReturn(builder);
        when(builder.setNoParent()).thenReturn(builder);
        when(builder.setSpanKind(SpanKind.INTERNAL)).thenReturn(builder);
        when(builder.setAttribute("job.system", "xxl-job")).thenReturn(builder);
        when(builder.setAttribute("job.name", "sampleJob")).thenReturn(builder);
        when(builder.startSpan()).thenReturn(span);
        when(span.makeCurrent()).thenReturn(() -> { });
        when(span.setStatus(StatusCode.ERROR, "handler reported failure")).thenReturn(span);
        when(span.recordException(any(Throwable.class))).thenReturn(span);
        when(span.setStatus(StatusCode.ERROR)).thenReturn(span);
    }

    @Test
    void createsBoundedRootSpanAndMarksReportedFailure() {
        XxlJobTrace trace = new XxlJobTrace(telemetry);

        assertTrue(trace.run("sampleJob", () -> true));
        assertFalse(trace.run("sampleJob", () -> false));

        verify(builder, org.mockito.Mockito.times(2)).setNoParent();
        verify(builder, org.mockito.Mockito.times(2)).setSpanKind(SpanKind.INTERNAL);
        verify(span).setStatus(StatusCode.ERROR, "handler reported failure");
        verify(span, org.mockito.Mockito.times(2)).end();
    }

    @Test
    void recordsThrownFailureAndRethrowsIt() {
        XxlJobTrace trace = new XxlJobTrace(telemetry);
        IllegalStateException failure = new IllegalStateException("failed");

        assertThrows(IllegalStateException.class, () -> trace.run("sampleJob", () -> { throw failure; }));

        verify(span).recordException(failure);
        verify(span).setStatus(StatusCode.ERROR);
        verify(span).end();
    }
}
