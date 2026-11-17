package com.roamly.trade.service;

import com.roamly.trade.dto.VoucherOrderSnapshot;

import com.roamly.trade.client.TradeStockGateway;
import com.roamly.trade.event.TradeOrderEventStore;
import com.roamly.trade.mapper.VoucherOrderMapper;
import com.roamly.trade.security.TradeAuthorityGateway;
import com.roamly.trade.transaction.ConsumerOrderCancelTransaction;
import com.roamly.trade.transaction.VoucherOrderExpiryTransaction;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.roamly.trade.exception.BusinessException;
import com.roamly.api.identity.ConsumerSummary;
import java.time.*;
import java.util.List;
import org.apache.seata.core.context.RootContext;
import org.junit.jupiter.api.Test;

/** 校验权限、状态裁决、返库失败边界和提交后恢复语义。 */
class ConsumerOrderCancelTest {
    private final VoucherOrderMapper orders = mock(VoucherOrderMapper.class);
    private final TradeStockGateway stock = mock(TradeStockGateway.class);
    private final TradeOrderEventStore events = mock(TradeOrderEventStore.class);
    private final Clock clock = Clock.fixed(Instant.parse("2026-11-03T10:00:00Z"), ZoneId.of("Asia/Shanghai"));
    private final ConsumerOrderCancelTransaction transaction = new ConsumerOrderCancelTransaction(orders, stock, events, clock);

    @Test void missingAndAllTerminalStatesNeverRestoreStockOrEmitEvents() {
        assertEquals("ORDER_NOT_FOUND", assertThrows(BusinessException.class, () -> transaction.cancel(1L, 7L, "r")).code());
        for (String state : List.of("PAID", "CANCELED", "COMPLETED", "REFUNDING", "REFUNDED")) {
            when(orders.findOwnedForUpdate(1L, 7L)).thenReturn(order(state, 2L, 2));
            assertEquals("ORDER_STATUS_CONFLICT", assertThrows(BusinessException.class, () -> transaction.cancel(1L, 7L, "r")).code());
        }
        verify(orders, never()).cancelIfPending(anyLong(), anyLong(), any());
        verifyNoInteractions(stock, events);
    }

    @Test void duePendingOrderLocksThenCancelsRestoresAndEmitsWithinGlobalXid() {
        var order = order("PENDING_PAYMENT", 2L, 2);
        when(orders.findOwnedForUpdate(1L, 7L)).thenReturn(order);
        when(orders.cancelIfPending(1L, 7L, LocalDateTime.now(clock))).thenReturn(1);
        RootContext.bind("cancel-xid");
        try {
            assertEquals("cancel-xid", transaction.cancel(1L, 7L, "r"));
            var sequence = inOrder(orders, stock, events);
            sequence.verify(orders).findOwnedForUpdate(1L, 7L);
            sequence.verify(orders).cancelIfPending(1L, 7L, LocalDateTime.now(clock));
            sequence.verify(stock).restoreCanceled(2L, 2, VoucherOrderExpiryTransaction.restoreKey(1L));
            sequence.verify(events).appendCanceled(order, "r", "cancel-xid");
        } finally { RootContext.unbind(); }
    }

    @Test void conditionalLoserNeverRestoresAndStockFailureNeverAppendsSuccess() {
        when(orders.findOwnedForUpdate(1L, 7L)).thenReturn(order("PENDING_PAYMENT", 2L, 2));
        assertEquals(409, assertThrows(BusinessException.class, () -> transaction.cancel(1L, 7L, "r")).status());
        verifyNoInteractions(stock, events);
        when(orders.cancelIfPending(anyLong(), anyLong(), any())).thenReturn(1);
        when(stock.restoreCanceled(anyLong(), anyInt(), anyString())).thenThrow(new BusinessException(503, "PRODUCT_AUTHORITY_UNAVAILABLE", "down"));
        assertEquals(503, assertThrows(BusinessException.class, () -> transaction.cancel(1L, 7L, "r")).status());
        verifyNoInteractions(events);
    }

    @Test void nullableProductSkipsStockAndNullableQuantityRestoresOne() {
        when(orders.findOwnedForUpdate(1L, 7L)).thenReturn(order("PENDING_PAYMENT", null, null));
        when(orders.cancelIfPending(anyLong(), anyLong(), any())).thenReturn(1);
        transaction.cancel(1L, 7L, "r"); verifyNoInteractions(stock);
        when(orders.findOwnedForUpdate(1L, 7L)).thenReturn(order("PENDING_PAYMENT", 2L, null));
        transaction.cancel(1L, 7L, "r");
        verify(stock).restoreCanceled(2L, 1, VoucherOrderExpiryTransaction.restoreKey(1L));
    }

    @Test void identityFailureSkipsTransactionAndGlobalFailureSkipsConfirmation() {
        var authority = mock(TradeAuthorityGateway.class);
        var tx = mock(ConsumerOrderCancelTransaction.class);
        var service = new ConsumerOrderCancelService(authority, tx, events);
        when(authority.requireConsumer()).thenThrow(new BusinessException(401, "UNAUTHORIZED", "denied"));
        assertThrows(BusinessException.class, () -> service.cancel(1L)); verifyNoInteractions(tx, events);
        var consumer = mock(ConsumerSummary.class); when(consumer.id()).thenReturn("7");
        doReturn(consumer).when(authority).requireConsumer(); when(authority.requestId()).thenReturn("r");
        when(tx.cancel(1L, 7L, "r")).thenThrow(new IllegalStateException("rollback"));
        assertThrows(IllegalStateException.class, () -> service.cancel(1L)); verifyNoInteractions(events);
    }

    @Test void confirmationFailureAfterGlobalCommitDoesNotTurnSuccessIntoFailure() {
        var authority = mock(TradeAuthorityGateway.class);
        var tx = mock(ConsumerOrderCancelTransaction.class);
        var consumer = mock(ConsumerSummary.class); when(consumer.id()).thenReturn("7");
        when(authority.requireConsumer()).thenReturn(consumer); when(authority.requestId()).thenReturn("r");
        when(tx.cancel(1L, 7L, "r")).thenReturn("xid");
        doThrow(new IllegalStateException("retry later")).when(events).markGlobalCommitted("xid");
        assertDoesNotThrow(() -> new ConsumerOrderCancelService(authority, tx, events).cancel(1L));
    }

    private VoucherOrderSnapshot order(String status, Long product, Integer quantity) {
        var created = LocalDateTime.now(clock).minusMinutes(20);
        return new VoucherOrderSnapshot(1L, 7L, product, null, "历史标题", quantity, 500L, 1000L, 40L, 60L, 900L,
                "ROAMLY", "DIRECT", status, "NONE", created.plusMinutes(15), "key", "fingerprint", created,
                null, created, null, null);
    }
}
