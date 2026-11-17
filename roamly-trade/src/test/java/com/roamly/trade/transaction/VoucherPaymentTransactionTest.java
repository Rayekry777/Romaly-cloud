package com.roamly.trade.transaction;

import com.roamly.trade.event.TradeOrderEventStore;
import com.roamly.trade.mapper.VoucherOrderMapper;
import com.roamly.trade.security.TradeAuthorityGateway;
import com.roamly.trade.service.TradeVoucherIssuer;
import com.roamly.trade.dto.VoucherOrderSnapshot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.roamly.trade.exception.BusinessException;
import com.roamly.api.finance.PaymentCaptureReceipt;
import com.roamly.api.finance.PaymentResolutionReceipt;
import com.roamly.api.product.ProductPurchaseSnapshot;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import org.apache.seata.spring.annotation.GlobalTransactional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** 固定支付全局事务的锁顺序、失败边界和成功事实集合。 */
class VoucherPaymentTransactionTest {
    private static final Clock CLOCK = Clock.fixed(
            Instant.parse("2026-10-25T02:30:15Z"), ZoneId.of("Asia/Shanghai"));
    private final VoucherOrderMapper orders = mock(VoucherOrderMapper.class);
    private final TradeAuthorityGateway authorities = mock(TradeAuthorityGateway.class);
    private final TradeVoucherIssuer vouchers = mock(TradeVoucherIssuer.class);
    private final TradeOrderEventStore events = mock(TradeOrderEventStore.class);
    private final VoucherPaymentTransaction transaction =
            new VoucherPaymentTransaction(orders, authorities, vouchers, events, CLOCK);
    private final VoucherOrderSnapshot order = order("PENDING_PAYMENT",
            LocalDateTime.of(2026, 10, 25, 10, 45));

    @BeforeEach
    void setUp() {
        when(orders.findOwnedForUpdate(31L, 7L)).thenReturn(order);
        when(authorities.resolvePayment(31L, "resolution"))
                .thenReturn(new PaymentResolutionReceipt(false, null));
    }

    @Test
    void declaresShortRollbackGlobalTransaction() throws Exception {
        var method = VoucherPaymentTransaction.class.getMethod("pay", long.class, long.class,
                String.class, String.class, ProductPurchaseSnapshot.class);
        var global = method.getAnnotation(GlobalTransactional.class);
        assertEquals("roamly-pay-voucher-order", global.name());
        assertEquals(10_000, global.timeoutMills());
        assertTrue(java.util.List.of(global.rollbackFor()).contains(Exception.class));
    }

    @Test
    void successfulPaymentAdvancesOrderIssuesVouchersConfirmsSalesAndWritesOutbox() {
        var payment = receipt("SUCCEEDED");
        var product = product();
        when(authorities.capturePayment(order, "MOCK_SUCCESS", "resolution",
                LocalDateTime.of(2026, 10, 25, 10, 30, 15))).thenReturn(payment);
        when(orders.markPaid(31L, LocalDateTime.of(2026, 10, 25, 10, 30, 15))).thenReturn(1);
        when(vouchers.issue(any(), any(), any())).thenReturn(true);

        var outcome = transaction.pay(31L, 7L, "MOCK_SUCCESS", "resolution", product);

        assertEquals("PAID", outcome.order().status());
        verify(vouchers).issue(any(VoucherOrderSnapshot.class), any(ProductPurchaseSnapshot.class),
                any(LocalDateTime.class));
        verify(authorities).confirmSold(8L, 2, "payment-sold-31");
        verify(events).appendPaid(any(VoucherOrderSnapshot.class), any(PaymentCaptureReceipt.class),
                any(), any());
    }

    @Test
    void failedPaymentPersistsOnlyFinanceFact() {
        when(authorities.capturePayment(order, "MOCK_FAILURE", "resolution",
                LocalDateTime.of(2026, 10, 25, 10, 30, 15))).thenReturn(receipt("FAILED"));

        var outcome = transaction.pay(31L, 7L, "MOCK_FAILURE", "resolution", null);

        assertEquals("FAILED", outcome.payment().status());
        verify(orders, never()).markPaid(any(), any());
        verify(vouchers, never()).issue(any(), any(), any());
        verify(authorities, never()).confirmSold(any(), any(Integer.class), any());
    }

    @Test
    void existingFactWinsBeforeStatusOrDeadlineChecks() {
        var paid = receipt("SUCCEEDED");
        when(orders.findOwnedForUpdate(31L, 7L)).thenReturn(order("CANCELED",
                LocalDateTime.of(2026, 10, 25, 10, 0)));
        when(authorities.resolvePayment(31L, "resolution"))
                .thenReturn(new PaymentResolutionReceipt(true, paid));

        var outcome = transaction.pay(31L, 7L, "MOCK_FAILURE", "resolution", null);

        assertEquals("SUCCEEDED", outcome.payment().status());
        verify(authorities, never()).capturePayment(any(), any(), any(), any());
    }

    @Test
    void rejectsExpiredOrderBeforeCreatingPaymentFact() {
        when(orders.findOwnedForUpdate(31L, 7L)).thenReturn(order("PENDING_PAYMENT",
                LocalDateTime.of(2026, 10, 25, 10, 30, 15)));

        var error = assertThrows(BusinessException.class,
                () -> transaction.pay(31L, 7L, "MOCK_SUCCESS", "resolution", product()));

        assertEquals("ORDER_PAYMENT_EXPIRED", error.code());
        verify(authorities, never()).capturePayment(any(), any(), any(), any());
    }

    private PaymentCaptureReceipt receipt(String status) {
        return new PaymentCaptureReceipt("901", "31", "MOCK", status, 900L,
                "FAILED".equals(status) ? "模拟支付失败" : null,
                LocalDateTime.of(2026, 10, 25, 10, 30, 15));
    }

    private ProductPurchaseSnapshot product() {
        return new ProductPurchaseSnapshot("8", "10", "MULTI_USE", "次卡", null,
                500L, 20L, 30L, 3, 5, 8, "APPROVED", "ON_SALE", null, null,
                "DAYS_AFTER_PURCHASE", null, null, 30, 4);
    }

    private VoucherOrderSnapshot order(String status, LocalDateTime expiresAt) {
        return new VoucherOrderSnapshot(31L, 7L, 8L, 10L, "次卡", 2, 500L, 1000L,
                40L, 60L, 900L, "ROAMLY", "DIRECT", status, "NONE", expiresAt,
                "order-key-31", "fingerprint", LocalDateTime.of(2026, 10, 25, 10, 15),
                null, LocalDateTime.of(2026, 10, 25, 10, 15), null, null);
    }
}
