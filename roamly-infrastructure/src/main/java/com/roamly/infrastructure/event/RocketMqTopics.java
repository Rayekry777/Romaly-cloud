package com.roamly.infrastructure.event;

import java.util.Map;

/** Maps committed logical topic names to the fixed RocketMQ namespace without rewriting stored events. */
public final class RocketMqTopics {
    private static final Map<String, String> TOPICS = Map.of(
            "roamly.domain-event", "roamly-domain-event",
            "roamly.order-delay", "roamly-order-delay",
            "roamly.refund-execution", "roamly-refund-execution",
            "roamly.realtime-event", "roamly-realtime-event",
            "roamly.dead-letter", "roamly-dead-letter");

    private RocketMqTopics() { }

    /** Rejects unknown topics instead of allowing arbitrary broker resources or silent spelling changes. */
    public static String physical(String logical) {
        String topic = logical == null ? null : TOPICS.get(logical);
        if (topic == null) throw new IllegalArgumentException("Unsupported logical RocketMQ topic");
        return topic;
    }
}
