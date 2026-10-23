package com.roamly.trade;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.ray.exception.BusinessException;
import com.roamly.api.identity.ConsumerSummary;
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

    private VoucherOrderSnapshot order(String status, LocalDateTime expiresAt) {
        return new VoucherOrderSnapshot(91L, 7L, 31L, 10L, "套餐", 2, 500L, 1000L,
                40L, 60L, 900L, "ROAMLY", "DIRECT", status, "NONE", expiresAt,
                "order-key-91", "fingerprint", LocalDateTime.of(2026, 10, 23, 15, 45),
                null, LocalDateTime.of(2026, 10, 23, 15, 45), null, null);
    }
}
