package com.roamly.infrastructure.observability;

import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.context.Scope;
import java.util.Objects;
import java.util.function.BooleanSupplier;

/** Creates one bounded root span for an XXL-JOB handler invocation. */
public final class XxlJobTrace {
    private final OpenTelemetry telemetry;

    /** Uses the service OpenTelemetry instance so normal sampling and OTLP export settings apply. */
    public XxlJobTrace(OpenTelemetry telemetry) {
        this.telemetry = Objects.requireNonNull(telemetry);
    }

    /** Runs a handler and marks both reported failures and thrown failures on its span. */
    public boolean run(String handlerName, BooleanSupplier handler) {
        Objects.requireNonNull(handlerName);
        Objects.requireNonNull(handler);
        var span = telemetry.getTracer("com.roamly.infrastructure.observability")
                .spanBuilder("execute " + handlerName)
                .setNoParent()
                .setSpanKind(SpanKind.INTERNAL)
                .setAttribute("job.system", "xxl-job")
                .setAttribute("job.name", handlerName)
                .startSpan();
        try (Scope ignored = span.makeCurrent()) {
            boolean succeeded = handler.getAsBoolean();
            if (!succeeded) span.setStatus(StatusCode.ERROR, "handler reported failure");
            return succeeded;
        } catch (RuntimeException | Error exception) {
            span.recordException(exception).setStatus(StatusCode.ERROR);
            throw exception;
        } finally {
            span.end();
        }
    }
}
