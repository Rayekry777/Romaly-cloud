package com.roamly.infrastructure.event;

import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.propagation.TextMapGetter;
import io.opentelemetry.context.propagation.TextMapSetter;
import java.util.Objects;
import org.apache.rocketmq.common.message.Message;

/** Propagates only the configured OpenTelemetry text context through RocketMQ user properties. */
public final class RocketMqTraceContext {
    private static final TextMapSetter<Message> SETTER = Message::putUserProperty;
    private static final TextMapGetter<Message> GETTER = new TextMapGetter<>() {
        @Override public Iterable<String> keys(Message carrier) { return carrier.getProperties().keySet(); }
        @Override public String get(Message carrier, String key) { return carrier.getProperty(key); }
    };

    private RocketMqTraceContext() { }

    public static void inject(OpenTelemetry telemetry, Message message, Context context) {
        Objects.requireNonNull(telemetry).getPropagators().getTextMapPropagator()
                .inject(Objects.requireNonNull(context), Objects.requireNonNull(message), SETTER);
    }

    public static Context extract(OpenTelemetry telemetry, Message message) {
        return Objects.requireNonNull(telemetry).getPropagators().getTextMapPropagator()
                .extract(Context.root(), Objects.requireNonNull(message), GETTER);
    }
}
