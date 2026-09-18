package com.roamly.api.event;

import java.time.Instant;
import java.util.Objects;
import tools.jackson.databind.JsonNode;

/** Immutable event envelope; consumers must not interpret this as an authoritative command snapshot. */
public record DomainEvent(String eventId,String eventType,String aggregateType,String aggregateId,
        long aggregateVersion,Instant occurredAt,String traceId,String producerService,JsonNode payload) {
    public DomainEvent {
        require(eventId,64); require(eventType,96); require(aggregateType,64); require(aggregateId,64);
        require(traceId,128); require(producerService,64);
        if(aggregateVersion<0) throw new IllegalArgumentException("Negative aggregate version");
        Objects.requireNonNull(occurredAt);
        payload=Objects.requireNonNull(payload).deepCopy();
    }
    @Override public JsonNode payload() { return payload.deepCopy(); }
    private static void require(String text,int maximum) {
        if(text==null || text.isBlank() || text.length()>maximum) throw new IllegalArgumentException("Invalid event field");
    }
}
