package com.roamly.trade.service;

import com.roamly.trade.dto.VoucherOrderSnapshot;

import com.roamly.trade.event.TradeOrderEventStore;
import com.roamly.trade.mapper.VoucherOrderMapper;
import com.roamly.trade.security.TradeAuthorityGateway;
import com.roamly.trade.transaction.VoucherOrderTransaction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.roamly.trade.exception.BusinessException;
import com.roamly.api.identity.ConsumerSummary;
import com.roamly.api.product.ProductPurchaseSnapshot;
import java.time.LocalDateTime;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class VoucherOrderServiceTest {
    private final TradeAuthorityGateway authorities = mock(TradeAuthorityGateway.class);
    private final VoucherOrderMapper orders = mock(VoucherOrderMapper.class);
    private final VoucherOrderLock lock = mock(VoucherOrderLock.class);
    private final VoucherOrderTransaction transaction = mock(VoucherOrderTransaction.class);
    private final TradeOrderEventStore events = mock(TradeOrderEventStore.class);
    private final VoucherOrderService service = new VoucherOrderService(
            authorities, orders, lock, transaction, events);

    @BeforeEach
    @SuppressWarnings("unchecked")
    void executeLockAction() {
        when(lock.execute(any(), any(), any())).thenAnswer(invocation ->
                ((Supplier<Object>) invocation.getArgument(2)).get());
        when(authorities.requireConsumer()).thenReturn(new ConsumerSummary("7", null, null));
    }

    @Test
    void orchestratesAuthoritiesAndResolvesCommittedOutbox() {
        ProductPurchaseSnapshot product = product();
        VoucherOrderSnapshot order = order(VoucherOrderTransaction.fingerprint(31L, 2));
        when(authorities.product(31L)).thenReturn(product);
        when(transaction.create(7L, 31L, product, 2, "order-key-41",
                VoucherOrderTransaction.fingerprint(31L, 2)))
                .thenReturn(new VoucherOrderTransaction.Created(order, "xid-41"));

        var result = service.create(31L, 2, "order-key-41");

        assertEquals("9001", result.id());
        assertEquals(900L, result.payAmount());
        verify(authorities).requireActiveShopForOrder("10");
        verify(events).markGlobalCommitted("xid-41");
    }

    @Test
    void sameKeyDifferentRequestFailsBeforeAuthoritiesAndTransaction() {
        when(orders.findByUserAndIdempotencyKey(7L, "order-key-41"))
                .thenReturn(order(VoucherOrderTransaction.fingerprint(31L, 1)));
        BusinessException error = assertThrows(BusinessException.class,
                () -> service.create(31L, 2, "order-key-41"));
        assertEquals("ORDER_IDEMPOTENCY_CONFLICT", error.code());
        verify(authorities, never()).product(any());
        verify(transaction, never()).create(any(), any(), any(), any(Integer.class), any(), any());
    }

    @Test
    void sameRequestReplayUsesCurrentProductOnlyForDisplayFields() {
        String fingerprint = VoucherOrderTransaction.fingerprint(31L, 2);
        VoucherOrderSnapshot stored = order(fingerprint);
        stored = new VoucherOrderSnapshot(stored.id(), stored.userId(), stored.productId(),
                stored.shopId(), stored.productTitle(), stored.quantity(), stored.unitPrice(),
                stored.totalAmount(), stored.merchantSubsidyAmount(), stored.platformDiscountAmount(),
                stored.payAmount(), stored.orderSource(), stored.dealChannel(), stored.status(),
                stored.afterSaleStatus(), stored.paymentExpireTime(), stored.idempotencyKey(),
                stored.requestFingerprint(), stored.createTime(), stored.payTime(), stored.updateTime(),
                null, null);
        when(orders.findByUserAndIdempotencyKey(7L, "order-key-41")).thenReturn(stored);
        when(authorities.product(31L)).thenReturn(product());

        var replay = service.create(31L, 2, "order-key-41");

        assertEquals("CASH", replay.productType());
        assertEquals("/v1/voucher-products/31/media/61/content", replay.productCover());
        verify(authorities, never()).requireActiveShopForOrder(any());
        verify(transaction, never()).create(any(), any(), any(), any(Integer.class), any(), any());
    }

    private ProductPurchaseSnapshot product() {
        return new ProductPurchaseSnapshot("31", "10", "CASH", "套餐", "61", 500L,
                20L, 30L, 1, 3, 8, "APPROVED", "ON_SALE", null, null,
                "RELATIVE", null, null, 30, 4);
    }

    private VoucherOrderSnapshot order(String fingerprint) {
        LocalDateTime now = LocalDateTime.of(2026, 10, 23, 16, 0);
        return new VoucherOrderSnapshot(9001L, 7L, 31L, 10L, "套餐", 2, 500L,
                1000L, 40L, 60L, 900L, "ROAMLY", "DIRECT", "PENDING_PAYMENT", "NONE",
                now.plusMinutes(15), "order-key-41", fingerprint, now, null, now, "CASH", "61");
    }
}
