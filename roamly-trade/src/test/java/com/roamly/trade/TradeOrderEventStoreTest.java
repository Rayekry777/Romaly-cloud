package com.roamly.trade;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import com.roamly.api.event.DomainEvent;
import com.roamly.infrastructure.event.JdbcOutbox;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Arrays;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import tools.jackson.databind.json.JsonMapper;

class TradeOrderEventStoreTest {
    private static final Clock CLOCK = Clock.fixed(
            Instant.parse("2026-10-23T08:00:00Z"), ZoneOffset.UTC);

    @Test
    void explicitlySelectsTheProductionConstructorForSpring() {
        long annotated = Arrays.stream(TradeOrderEventStore.class.getDeclaredConstructors())
                .filter(value -> value.isAnnotationPresent(
                        org.springframework.beans.factory.annotation.Autowired.class)).count();
        assertEquals(1, annotated);
    }

    @Test
    void appendsMinimalOrderCreatedFactHeldByGlobalXid() {
        JdbcOutbox outbox = mock(JdbcOutbox.class);
        TradeOrderEventStore store = new TradeOrderEventStore(
                outbox, JsonMapper.builder().build(), CLOCK);

        store.appendCreated(order(), "request-order-9001", "seata-xid-9001");

        ArgumentCaptor<DomainEvent> event = ArgumentCaptor.forClass(DomainEvent.class);
        verify(outbox).append(event.capture(), eq("roamly.domain-event"), eq("seata-xid-9001"));
        assertEquals("OrderCreated", event.getValue().eventType());
        assertEquals("VoucherOrder", event.getValue().aggregateType());
        assertEquals("9001", event.getValue().aggregateId());
        assertEquals("roamly-trade", event.getValue().producerService());
        assertEquals("7", event.getValue().payload().path("userId").asString());
        assertEquals(900L, event.getValue().payload().path("payAmount").asLong());
        assertEquals(true, event.getValue().payload().path("idempotencyKey").isMissingNode());
    }

    @Test
    void appendsOrderClosedFactWithExpiryReasonAndNextVersion() {
        JdbcOutbox outbox = mock(JdbcOutbox.class);
        TradeOrderEventStore store = new TradeOrderEventStore(
                outbox, JsonMapper.builder().build(), CLOCK);

        store.appendClosed(order(), "request-close-9001", "seata-close-9001");

        ArgumentCaptor<DomainEvent> event = ArgumentCaptor.forClass(DomainEvent.class);
        verify(outbox).append(event.capture(), eq("roamly.domain-event"), eq("seata-close-9001"));
        assertEquals("OrderClosed", event.getValue().eventType());
        assertEquals(1, event.getValue().aggregateVersion());
        assertEquals("CANCELED", event.getValue().payload().path("status").asString());
        assertEquals("PAYMENT_EXPIRED", event.getValue().payload().path("reason").asString());
    }

    @Test
    void resolvesOnlyExplicitNonblankGlobalTransaction() {
        JdbcOutbox outbox = mock(JdbcOutbox.class);
        TradeOrderEventStore store = new TradeOrderEventStore(
                outbox, JsonMapper.builder().build(), CLOCK);

        store.markGlobalCommitted(null);
        store.markGlobalCommitted("seata-xid-9001");

        verify(outbox).resolveGlobalOutcome("seata-xid-9001", JdbcOutbox.GlobalOutcome.COMMITTED,
                "seata-global-transaction-returned-success");
    }

    private VoucherOrderSnapshot order() {
        LocalDateTime now = LocalDateTime.ofInstant(CLOCK.instant(), ZoneOffset.UTC);
        return new VoucherOrderSnapshot(9001L, 7L, 31L, 10L, "套餐", 2, 500L,
                1000L, 40L, 60L, 900L, "ROAMLY", "DIRECT", "PENDING_PAYMENT",
                "NONE", now.plusMinutes(15), "secret-order-key", "fingerprint", now,
                null, now, "CASH", "61");
    }
}
