package com.roamly.trade.transaction;

import com.roamly.trade.event.TradeOrderEventStore;
import com.roamly.trade.mapper.VoucherOrderMapper;
import com.roamly.trade.security.TradeAuthorityGateway;
import com.roamly.trade.dto.VoucherOrderSnapshot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.baomidou.mybatisplus.core.incrementer.IdentifierGenerator;
import com.roamly.trade.exception.BusinessException;
import com.roamly.api.product.ProductPurchaseSnapshot;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.lang.reflect.Method;
import org.junit.jupiter.api.Test;

class VoucherOrderTransactionTest {
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-10-23T08:00:00.123456789Z"),
            ZoneId.of("Asia/Shanghai"));
    private final VoucherOrderMapper orders = mock(VoucherOrderMapper.class);
    private final TradeAuthorityGateway authorities = mock(TradeAuthorityGateway.class);
    private final TradeOrderEventStore events = mock(TradeOrderEventStore.class);
    private final IdentifierGenerator identifiers = mock(IdentifierGenerator.class);
    private final VoucherOrderTransaction transaction = new VoucherOrderTransaction(
            orders, authorities, events, identifiers, CLOCK);

    @Test
    void declaresBothGlobalAndLocalTransactionBoundaries() throws Exception {
        Method method = VoucherOrderTransaction.class.getMethod("create", Long.class, Long.class,
                ProductPurchaseSnapshot.class, int.class, String.class, String.class);
        var global = method.getAnnotation(org.apache.seata.spring.annotation.GlobalTransactional.class);
        var local = method.getAnnotation(org.springframework.transaction.annotation.Transactional.class);

        assertEquals("roamly-create-voucher-order", global.name());
        assertEquals(10_000, global.timeoutMills());
        assertEquals(Exception.class, global.rollbackFor()[0]);
        assertEquals(0, local.rollbackFor().length);
    }

    @Test
    void reservesVersionedStockAndWritesImmutableOrderSnapshotAndOutbox() {
        when(orders.sumNonCanceledQuantity(7L, 31L)).thenReturn(1L);
        when(identifiers.nextId(any())).thenReturn(9001L);
        when(orders.insert(any())).thenReturn(1);

        var result = transaction.create(7L, 31L, product(), 2, "order-key-31",
                VoucherOrderTransaction.fingerprint(31L, 2));

        assertEquals(9001L, result.order().id());
        assertEquals(1000L, result.order().totalAmount());
        assertEquals(900L, result.order().payAmount());
        assertEquals("PENDING_PAYMENT", result.order().status());
        assertEquals(0, result.order().paymentExpireTime().getNano());
        verify(authorities).reserveStock(org.mockito.ArgumentMatchers.eq(31L),
                org.mockito.ArgumentMatchers.eq(2), org.mockito.ArgumentMatchers.eq(4),
                org.mockito.ArgumentMatchers.matches("order-reserve:[a-f0-9]{64}"));
        verify(events).appendCreated(any(), any(), any());
    }

    @Test
    void rejectsHistoricalLimitBeforeStockReservation() {
        when(orders.sumNonCanceledQuantity(7L, 31L)).thenReturn(2L);
        BusinessException error = assertThrows(BusinessException.class,
                () -> transaction.create(7L, 31L, product(), 2, "order-key-32",
                        VoucherOrderTransaction.fingerprint(31L, 2)));
        assertEquals("VOUCHER_PURCHASE_LIMIT_REACHED", error.code());
        verify(authorities, never()).reserveStock(any(), any(), any(), any());
        verify(orders, never()).insert(any());
    }

    @Test
    void sameUserKeyWithDifferentFingerprintConflictsWithoutRemoteWrite() {
        when(orders.findByUserAndIdempotencyKey(7L, "order-key-33"))
                .thenReturn(existing("different"));
        BusinessException error = assertThrows(BusinessException.class,
                () -> transaction.create(7L, 31L, product(), 1, "order-key-33",
                        VoucherOrderTransaction.fingerprint(31L, 1)));
        assertEquals("ORDER_IDEMPOTENCY_CONFLICT", error.code());
        verify(authorities, never()).reserveStock(any(), any(), any(), any());
    }

    private ProductPurchaseSnapshot product() {
        return new ProductPurchaseSnapshot("31", "10", "CASH", "套餐", "61",
                500L, 20L, 30L, 1, 3, 8, "APPROVED", "ON_SALE", null, null,
                "RELATIVE", null, null, 30, 4);
    }

    private VoucherOrderSnapshot existing(String fingerprint) {
        return new VoucherOrderSnapshot(9001L, 7L, 31L, 10L, "套餐", 1, 500L,
                500L, 20L, 30L, 450L, "ROAMLY", "DIRECT", "PENDING_PAYMENT", "NONE",
                java.time.LocalDateTime.now(CLOCK).plusMinutes(15), "order-key-33", fingerprint,
                java.time.LocalDateTime.now(CLOCK), null, java.time.LocalDateTime.now(CLOCK), null, null);
    }
}
