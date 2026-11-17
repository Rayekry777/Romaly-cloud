package com.roamly.trade.service;

import com.roamly.trade.dto.VoucherOrderSnapshot;

import com.roamly.trade.config.TradePaymentProperties;
import com.roamly.trade.event.TradeOrderEventStore;
import com.roamly.trade.mapper.VoucherOrderMapper;
import com.roamly.trade.security.TradeAuthorityGateway;
import com.roamly.trade.transaction.VoucherPaymentTransaction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;

import com.roamly.trade.dto.VoucherPaymentDTO;
import com.roamly.trade.exception.BusinessException;
import com.roamly.api.finance.PaymentCaptureReceipt;
import com.roamly.api.finance.PaymentResolutionReceipt;
import com.roamly.api.identity.ConsumerSummary;
import com.roamly.api.product.ProductPurchaseSnapshot;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class VoucherPaymentServiceTest {
    private static final Clock CLOCK = Clock.fixed(
            Instant.parse("2026-10-23T08:00:00Z"), ZoneId.of("Asia/Shanghai"));
    private final TradeAuthorityGateway authorities = mock(TradeAuthorityGateway.class);
    private final VoucherOrderMapper orders = mock(VoucherOrderMapper.class);
    private final TradePaymentProperties properties = new TradePaymentProperties();
    private final VoucherPaymentService service =
            new VoucherPaymentService(authorities, orders, properties, CLOCK);

    @BeforeEach
    void setUp() {
        properties.setMode("MOCK");
        when(authorities.requireConsumer()).thenReturn(new ConsumerSummary("7", "旅人", null));
    }

    @Test
    void returnsMonolithCompatibleMockPreparationWithoutWriting() {
        VoucherOrderSnapshot order = order("PENDING_PAYMENT", LocalDateTime.of(2026, 10, 23, 16, 15));
        when(orders.findOwnedById(91L, 7L)).thenReturn(order);

        var result = service.prepare(91L);

        assertEquals("MOCK", result.paymentMode());
        assertTrue(result.paymentAvailable());
        assertEquals("91", result.orderId());
        assertEquals("PENDING", result.status());
        assertEquals(900L, result.amount());
        assertEquals(order.paymentExpireTime(), result.paymentExpireTime());
        verify(orders).findOwnedById(91L, 7L);
    }

    @Test
    void exposesDisabledAndWechatAsUnavailable() {
        when(orders.findOwnedById(91L, 7L)).thenReturn(
                order("PENDING_PAYMENT", LocalDateTime.of(2026, 10, 23, 16, 15)));
        properties.setMode("DISABLED");
        var disabled = service.prepare(91L);
        assertFalse(disabled.paymentAvailable());
        assertEquals("DISABLED", disabled.paymentMode());

        properties.setMode("WECHAT");
        var wechat = service.prepare(91L);
        assertFalse(wechat.paymentAvailable());
        assertEquals("WECHAT", wechat.paymentMode());
    }

    @Test
    void hidesForeignOrderAndRejectsNonPendingState() {
        BusinessException missing = assertThrows(BusinessException.class, () -> service.prepare(91L));
        assertEquals("ORDER_NOT_FOUND", missing.code());

        when(orders.findOwnedById(91L, 7L)).thenReturn(
                order("PAID", LocalDateTime.of(2026, 10, 23, 16, 15)));
        BusinessException status = assertThrows(BusinessException.class, () -> service.prepare(91L));
        assertEquals("ORDER_STATUS_CONFLICT", status.code());
    }

    @Test
    void rejectsDeadlineAtOrBeforeServerTime() {
        when(orders.findOwnedById(91L, 7L)).thenReturn(
                order("PENDING_PAYMENT", LocalDateTime.of(2026, 10, 23, 16, 0)));

        BusinessException expired = assertThrows(BusinessException.class, () -> service.prepare(91L));

        assertEquals("ORDER_PAYMENT_EXPIRED", expired.code());
    }

    @Test
    void replaysFirstFinanceFactBeforeOrderStatusChecks() {
        VoucherPaymentTransaction transaction = mock(VoucherPaymentTransaction.class);
        TradeOrderEventStore events = mock(TradeOrderEventStore.class);
        VoucherPaymentService payment = new VoucherPaymentService(
                authorities, orders, properties, CLOCK, transaction, events);
        VoucherOrderSnapshot canceled = order("CANCELED", LocalDateTime.of(2026, 10, 23, 15, 55));
        when(orders.findOwnedById(91L, 7L)).thenReturn(canceled);
        var failed = new PaymentCaptureReceipt("801", "91", "MOCK", "FAILED", 900L,
                "模拟支付失败", LocalDateTime.of(2026, 10, 23, 15, 50));
        when(authorities.resolvePayment(any(), any()))
                .thenReturn(new PaymentResolutionReceipt(true, failed));

        var result = payment.pay(91L, new VoucherPaymentDTO("MOCK_SUCCESS"), "payment-key-91");

        assertEquals("FAILED", result.status());
        verify(transaction, never()).pay(anyLong(), anyLong(), any(), any(), any());
    }

    @Test
    void delegatesNewSuccessToGlobalTransactionWithProductAuthoritySnapshot() {
        VoucherPaymentTransaction transaction = mock(VoucherPaymentTransaction.class);
        TradeOrderEventStore events = mock(TradeOrderEventStore.class);
        VoucherPaymentService payment = new VoucherPaymentService(
                authorities, orders, properties, CLOCK, transaction, events);
        VoucherOrderSnapshot pending = order("PENDING_PAYMENT", LocalDateTime.of(2026, 10, 23, 16, 15));
        when(orders.findOwnedById(91L, 7L)).thenReturn(pending);
        when(authorities.resolvePayment(any(), any()))
                .thenReturn(new PaymentResolutionReceipt(false, null));
        ProductPurchaseSnapshot product = new ProductPurchaseSnapshot("31", "10", "CASH", "套餐",
                null, 500L, 20L, 30L, 1, 3, 8, "APPROVED", "ON_SALE", null, null,
                "DAYS_AFTER_PURCHASE", null, null, 30, 4);
        when(authorities.product(31L)).thenReturn(product);
        var receipt = new PaymentCaptureReceipt("801", "91", "MOCK", "SUCCEEDED", 900L,
                null, LocalDateTime.of(2026, 10, 23, 16, 0));
        VoucherOrderSnapshot paid = new VoucherOrderSnapshot(pending.id(), pending.userId(), pending.productId(),
                pending.shopId(), pending.productTitle(), pending.quantity(), pending.unitPrice(), pending.totalAmount(),
                pending.merchantSubsidyAmount(), pending.platformDiscountAmount(), pending.payAmount(),
                pending.orderSource(), pending.dealChannel(), "PAID", pending.afterSaleStatus(),
                pending.paymentExpireTime(), pending.idempotencyKey(), pending.requestFingerprint(),
                pending.createTime(), LocalDateTime.of(2026, 10, 23, 16, 0),
                LocalDateTime.of(2026, 10, 23, 16, 0), null, null);
        String key = VoucherPaymentService.resolutionKey(91L, "payment-key-91");
        when(transaction.pay(91L, 7L, "MOCK_SUCCESS", key, product))
                .thenReturn(new VoucherPaymentTransaction.Outcome(receipt, paid, "xid-91"));

        var result = payment.pay(91L, new VoucherPaymentDTO("MOCK_SUCCESS"), "payment-key-91");

        assertEquals("SUCCEEDED", result.status());
        assertEquals(paid.payTime(), result.paidTime());
        verify(events).markGlobalCommitted("xid-91");
    }

    private VoucherOrderSnapshot order(String status, LocalDateTime expiresAt) {
        return new VoucherOrderSnapshot(91L, 7L, 31L, 10L, "套餐", 2, 500L, 1000L,
                40L, 60L, 900L, "ROAMLY", "DIRECT", status, "NONE", expiresAt,
                "order-key-91", "fingerprint", LocalDateTime.of(2026, 10, 23, 15, 45),
                null, LocalDateTime.of(2026, 10, 23, 15, 45), null, null);
    }
}
