package com.roamly.trade;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.matches;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.lang.reflect.Method;
import java.time.LocalDateTime;
import org.junit.jupiter.api.Test;

class VoucherOrderExpiryTransactionTest {
    private final VoucherOrderMapper orders = mock(VoucherOrderMapper.class);
    private final TradeStockGateway stock = mock(TradeStockGateway.class);
    private final TradeOrderEventStore events = mock(TradeOrderEventStore.class);
    private final VoucherOrderExpiryTransaction transaction =
            new VoucherOrderExpiryTransaction(orders, stock, events);

    @Test
    void declaresIndependentGlobalAndLocalTransactionBoundary() throws Exception {
        Method method = VoucherOrderExpiryTransaction.class.getMethod(
                "close", VoucherOrderSnapshot.class, LocalDateTime.class);
        var global = method.getAnnotation(org.apache.seata.spring.annotation.GlobalTransactional.class);
        var local = method.getAnnotation(org.springframework.transaction.annotation.Transactional.class);

        assertEquals("roamly-expire-voucher-order", global.name());
        assertEquals(10_000, global.timeoutMills());
        assertEquals(Exception.class, global.rollbackFor()[0]);
        assertEquals(0, local.rollbackFor().length);
    }

    @Test
    void closesThenRestoresWithStableKeyAndAppendsOutbox() {
        VoucherOrderSnapshot order = order(9001L, 2);
        LocalDateTime now = LocalDateTime.of(2026, 10, 23, 19, 0);
        when(orders.closeIfExpired(9001L, now)).thenReturn(1);
        when(stock.restore(org.mockito.ArgumentMatchers.eq(31L),
                org.mockito.ArgumentMatchers.eq(2), matches("order-expiry-restore:[a-f0-9]{64}")))
                .thenReturn("request-close-9001");

        VoucherOrderExpiryTransaction.Closed result = transaction.close(order, now);

        assertEquals(9001L, result.orderId());
        assertEquals("order-expiry-restore:13b7994fae9387c2e1b598524ba1204ae404d02fa67016ed86c74183ab1aafca",
                VoucherOrderExpiryTransaction.restoreKey(9001L));
        verify(events).appendClosed(order, "request-close-9001", result.xid());
    }

    @Test
    void paymentRaceDoesNotRestoreStockOrAppendEvent() {
        VoucherOrderSnapshot order = order(9002L, 1);
        LocalDateTime now = LocalDateTime.of(2026, 10, 23, 19, 0);
        when(orders.closeIfExpired(9002L, now)).thenReturn(0);

        assertNull(transaction.close(order, now));

        verify(stock, never()).restore(any(), any(Integer.class), any());
        verify(events, never()).appendClosed(any(), any(), any());
    }

    private VoucherOrderSnapshot order(Long id, Integer quantity) {
        LocalDateTime created = LocalDateTime.of(2026, 10, 23, 18, 30);
        return new VoucherOrderSnapshot(id, 7L, 31L, 10L, "套餐", quantity, 500L,
                500L * quantity, 20L * quantity, 30L * quantity, 450L * quantity,
                "ROAMLY", "DIRECT", "PENDING_PAYMENT", "NONE", created.plusMinutes(15),
                "order-key", "fingerprint", created, null, created, null, null);
    }
}
