package com.roamly.trade.event;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.roamly.api.event.DomainEvent;
import com.roamly.infrastructure.event.JdbcOutbox;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class TradeAuditEventStoreTest {
    @Test void successAndFailureEventsUseExactMerchantAuditContractWithoutNoteContent() {
        var outbox = mock(JdbcOutbox.class);
        var instant = Instant.parse("2026-11-05T01:00:00Z");
        var store = new TradeAuditEventStore(outbox, Clock.fixed(instant, ZoneOffset.UTC));
        store.appendNote("7", 9, "SUCCEEDED", "备注已清空", "trace");
        store.appendNote("7", 9, "FAILED", "业务事务已回滚", null);
        var events = ArgumentCaptor.forClass(DomainEvent.class);
        verify(outbox, times(2)).append(events.capture(), eq("roamly.domain-event"), isNull());
        var first = events.getAllValues().getFirst(); var failed = events.getAllValues().getLast();
        assertEquals("OperationAuditRecorded", first.eventType()); assertEquals("roamly-trade", first.producerService());
        assertEquals("VoucherRedemption", first.aggregateType()); assertEquals("9", first.aggregateId());
        assertEquals(instant, first.occurredAt()); assertEquals("trace", first.traceId());
        var payload = first.payload();
        assertEquals("MERCHANT", payload.path("actorType").asString()); assertEquals("7", payload.path("actorId").asString());
        assertEquals("REDEMPTION_NOTE_UPDATED", payload.path("action").asString());
        assertEquals("VOUCHER_REDEMPTION", payload.path("objectType").asString()); assertEquals("9", payload.path("objectId").asString());
        assertEquals("SUCCEEDED", payload.path("result").asString()); assertEquals("备注已清空", payload.path("reason").asString());
        assertEquals("FAILED", failed.payload().path("result").asString());
        assertEquals("业务事务已回滚", failed.payload().path("reason").asString());
        assertEquals(failed.eventId(), failed.traceId()); assertNotEquals(first.eventId(), failed.eventId());
        assertFalse(payload.has("note")); assertFalse(payload.has("token")); assertFalse(payload.has("shopId"));
    }
}
