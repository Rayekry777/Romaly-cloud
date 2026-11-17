package com.roamly.trade.service;

import com.roamly.trade.dto.VoucherOrderSnapshot;

import com.roamly.trade.event.TradeOrderEventStore;
import com.roamly.trade.mapper.VoucherOrderMapper;
import com.roamly.trade.transaction.VoucherOrderExpiryTransaction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import com.roamly.api.event.DomainEvent;
import tools.jackson.databind.node.JsonNodeFactory;
import org.junit.jupiter.api.Test;

class VoucherOrderExpiryServiceTest {
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-10-23T11:00:00Z"),
            ZoneId.of("Asia/Shanghai"));
    private final VoucherOrderMapper orders = mock(VoucherOrderMapper.class);
    private final VoucherOrderExpiryTransaction transaction = mock(VoucherOrderExpiryTransaction.class);
    private final TradeOrderEventStore events = mock(TradeOrderEventStore.class);
    private final VoucherOrderExpiryService service =
            new VoucherOrderExpiryService(orders, transaction, events, CLOCK);

    @Test
    void failedOrderIsRetainedAndDoesNotBlockNextOrder() {
        VoucherOrderSnapshot first = order(9001L);
        VoucherOrderSnapshot second = order(9002L);
        when(orders.findExpiredPending(LocalDateTime.now(CLOCK), 100))
                .thenReturn(List.of(first, second));
        when(transaction.close(first, LocalDateTime.now(CLOCK)))
                .thenThrow(new IllegalStateException("product unavailable"));
        when(transaction.close(second, LocalDateTime.now(CLOCK)))
                .thenReturn(new VoucherOrderExpiryTransaction.Closed(9002L, "xid-9002"));

        VoucherOrderExpiryService.ScanResult result = service.scanBatch();

        assertEquals(new VoucherOrderExpiryService.ScanResult(2, 1, 1), result);
        verify(events).markGlobalCommitted("xid-9002");
    }

    @Test
    void paymentRaceIsNeitherClosedNorRetained() {
        VoucherOrderSnapshot order = order(9003L);
        when(orders.findExpiredPending(any(), org.mockito.ArgumentMatchers.eq(100)))
                .thenReturn(List.of(order));
        when(transaction.close(any(), any())).thenReturn(null);

        assertEquals(new VoucherOrderExpiryService.ScanResult(1, 0, 0), service.scanBatch());
    }

    @Test
    void delayedMessageUsesDatabaseDeadlineAndRecordsTerminalPaymentRace() {
        VoucherOrderSnapshot order = order(9004L);
        DomainEvent event = new DomainEvent("delay-9004", "OrderCloseScheduled", "VoucherOrder", "9004",
                0, CLOCK.instant(), "trace", "roamly-trade", JsonNodeFactory.instance.objectNode());
        when(orders.findById(9004L)).thenReturn(order);
        when(transaction.closeScheduled(event, order, LocalDateTime.now(CLOCK)))
                .thenReturn(new VoucherOrderExpiryTransaction.ScheduledClose(
                        VoucherOrderExpiryTransaction.ScheduledOutcome.TERMINAL, null));

        assertEquals(VoucherOrderExpiryService.ScheduledResult.TERMINAL,
                service.closeScheduled(event, 9004L,
                        order.paymentExpireTime().plusNanos(579_000_000)));
    }

    private VoucherOrderSnapshot order(Long id) {
        LocalDateTime created = LocalDateTime.now(CLOCK).minusMinutes(20);
        return new VoucherOrderSnapshot(id, 7L, 31L, 10L, "套餐", 1, 500L,
                500L, 20L, 30L, 450L, "ROAMLY", "DIRECT", "PENDING_PAYMENT", "NONE",
                created.plusMinutes(15), "order-key-" + id, "fingerprint", created, null,
                created, null, null);
    }
}
