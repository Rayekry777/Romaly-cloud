package com.roamly.trade.event;

import com.roamly.trade.service.ProductGlobalCommitDeliveryService;
import com.roamly.trade.dto.VoucherOrderSnapshot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.doThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.roamly.api.event.DomainEvent;
import com.roamly.api.finance.PaymentCaptureReceipt;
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
    @Test void canceledHistoricalOrderCanHaveNullRelationshipsAndUsesUserReason() {
        var outbox = mock(JdbcOutbox.class);
        var store = new TradeOrderEventStore(outbox, JsonMapper.builder().build(), CLOCK);
        var original = order();
        var order = new VoucherOrderSnapshot(original.id(), original.userId(), null, null, original.productTitle(),
                null, original.unitPrice(), original.totalAmount(), original.merchantSubsidyAmount(),
                original.platformDiscountAmount(), original.payAmount(), original.orderSource(), original.dealChannel(),
                original.status(), original.afterSaleStatus(), original.paymentExpireTime(), original.idempotencyKey(),
                original.requestFingerprint(), original.createTime(), null, original.updateTime(), null, null);
        store.appendCanceled(order, "request", "xid");
        var captured = ArgumentCaptor.forClass(DomainEvent.class);
        verify(outbox).append(captured.capture(), eq("roamly.domain-event"), eq("xid"));
        assertEquals("USER_CANCELED", captured.getValue().payload().path("reason").asString());
        assertEquals(true, captured.getValue().payload().path("productId").isNull());
        assertEquals(1, captured.getValue().payload().path("quantity").asInt());
    }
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
        ProductGlobalCommitDeliveryService deliveries = mock(ProductGlobalCommitDeliveryService.class);
        TradeOrderEventStore store = new TradeOrderEventStore(
                outbox, JsonMapper.builder().build(), CLOCK, deliveries);

        store.appendCreated(order(), "request-order-9001", "seata-xid-9001");

        ArgumentCaptor<DomainEvent> event = ArgumentCaptor.forClass(DomainEvent.class);
        ArgumentCaptor<String> topic = ArgumentCaptor.forClass(String.class);
        verify(outbox, times(2)).append(event.capture(), topic.capture(), eq("seata-xid-9001"));
        DomainEvent created = event.getAllValues().get(0);
        assertEquals("OrderCreated", created.eventType());
        assertEquals("VoucherOrder", created.aggregateType());
        assertEquals("9001", created.aggregateId());
        assertEquals("roamly-trade", created.producerService());
        assertEquals("7", created.payload().path("userId").asString());
        assertEquals(900L, created.payload().path("payAmount").asLong());
        assertEquals(true, created.payload().path("idempotencyKey").isMissingNode());
        assertEquals("roamly.domain-event", topic.getAllValues().get(0));
        DomainEvent scheduled = event.getAllValues().get(1);
        assertEquals("OrderCloseScheduled", scheduled.eventType());
        assertEquals("9001", scheduled.payload().path("orderId").asString());
        assertEquals("2026-10-23T08:15", scheduled.payload().path("deliverAt").asString());
        assertEquals("roamly.order-delay", topic.getAllValues().get(1));
        verify(deliveries).registerInGlobalBranch("seata-xid-9001", created.eventId());
    }

    @Test
    void appendsOrderClosedFactWithExpiryReasonAndNextVersion() {
        JdbcOutbox outbox = mock(JdbcOutbox.class);
        ProductGlobalCommitDeliveryService deliveries = mock(ProductGlobalCommitDeliveryService.class);
        TradeOrderEventStore store = new TradeOrderEventStore(
                outbox, JsonMapper.builder().build(), CLOCK, deliveries);

        store.appendClosed(order(), "request-close-9001", "seata-close-9001");

        ArgumentCaptor<DomainEvent> event = ArgumentCaptor.forClass(DomainEvent.class);
        verify(outbox).append(event.capture(), eq("roamly.domain-event"), eq("seata-close-9001"));
        assertEquals("OrderClosed", event.getValue().eventType());
        assertEquals(1, event.getValue().aggregateVersion());
        assertEquals("CANCELED", event.getValue().payload().path("status").asString());
        assertEquals("PAYMENT_EXPIRED", event.getValue().payload().path("reason").asString());
        verify(deliveries).registerInGlobalBranch("seata-close-9001", event.getValue().eventId());
    }

    @Test
    void appendsPaymentFactAndRegistersProductCommitInsideTheBranch() {
        JdbcOutbox outbox = mock(JdbcOutbox.class);
        ProductGlobalCommitDeliveryService deliveries = mock(ProductGlobalCommitDeliveryService.class);
        TradeOrderEventStore store = new TradeOrderEventStore(
                outbox, JsonMapper.builder().build(), CLOCK, deliveries);
        VoucherOrderSnapshot original = order();
        LocalDateTime paidAt = LocalDateTime.ofInstant(CLOCK.instant(), ZoneOffset.UTC);
        VoucherOrderSnapshot paid = new VoucherOrderSnapshot(original.id(), original.userId(),
                original.productId(), original.shopId(), original.productTitle(), original.quantity(),
                original.unitPrice(), original.totalAmount(), original.merchantSubsidyAmount(),
                original.platformDiscountAmount(), original.payAmount(), original.orderSource(),
                original.dealChannel(), "PAID", original.afterSaleStatus(),
                original.paymentExpireTime(), original.idempotencyKey(), original.requestFingerprint(),
                original.createTime(), paidAt, paidAt, original.productType(), original.coverMediaId());
        PaymentCaptureReceipt receipt = new PaymentCaptureReceipt("payment-1", "9001", "MOCK",
                "SUCCEEDED", 900L, null, paidAt);

        store.appendPaid(paid, receipt, "request-paid", "seata-paid-9001");

        ArgumentCaptor<DomainEvent> events = ArgumentCaptor.forClass(DomainEvent.class);
        verify(outbox, times(3)).append(events.capture(), anyString(),
                eq("seata-paid-9001"));
        DomainEvent payment = events.getAllValues().getFirst();
        assertEquals("PaymentSucceeded", payment.eventType());
        verify(deliveries).registerInGlobalBranch("seata-paid-9001", payment.eventId());
    }

    @Test
    void resolvesOnlyExplicitNonblankGlobalTransaction() {
        JdbcOutbox outbox = mock(JdbcOutbox.class);
        ProductGlobalCommitDeliveryService productOutcomes = mock(ProductGlobalCommitDeliveryService.class);
        TradeOrderEventStore store = new TradeOrderEventStore(
                outbox, JsonMapper.builder().build(), CLOCK, productOutcomes);

        store.markGlobalCommitted(null);
        store.markGlobalCommitted("seata-xid-9001");

        verify(outbox).resolveGlobalOutcome("seata-xid-9001", JdbcOutbox.GlobalOutcome.COMMITTED,
                "seata-global-transaction-returned-success");
        verify(productOutcomes).confirmAfterGlobalCommit("seata-xid-9001");
    }

    @Test
    void stillConfirmsProductWhenLocalOutboxResolutionNeedsRecovery() {
        JdbcOutbox outbox = mock(JdbcOutbox.class);
        ProductGlobalCommitDeliveryService productOutcomes = mock(ProductGlobalCommitDeliveryService.class);
        TradeOrderEventStore store = new TradeOrderEventStore(
                outbox, JsonMapper.builder().build(), CLOCK, productOutcomes);
        doThrow(new IllegalStateException("trade database unavailable")).when(outbox)
                .resolveGlobalOutcome("seata-xid-9002", JdbcOutbox.GlobalOutcome.COMMITTED,
                        "seata-global-transaction-returned-success");

        assertThrows(IllegalStateException.class,
                () -> store.markGlobalCommitted("seata-xid-9002"));

        verify(productOutcomes).confirmAfterGlobalCommit("seata-xid-9002");
    }

    private VoucherOrderSnapshot order() {
        LocalDateTime now = LocalDateTime.ofInstant(CLOCK.instant(), ZoneOffset.UTC);
        return new VoucherOrderSnapshot(9001L, 7L, 31L, 10L, "套餐", 2, 500L,
                1000L, 40L, 60L, 900L, "ROAMLY", "DIRECT", "PENDING_PAYMENT",
                "NONE", now.plusMinutes(15), "secret-order-key", "fingerprint", now,
                null, now, "CASH", "61");
    }
}
