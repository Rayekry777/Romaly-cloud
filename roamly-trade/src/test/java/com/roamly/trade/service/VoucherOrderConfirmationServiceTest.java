package com.roamly.trade.service;

import com.roamly.trade.mapper.VoucherOrderConfirmationMapper;
import com.roamly.trade.security.TradeAuthorityGateway;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.roamly.trade.exception.BusinessException;
import com.roamly.api.identity.ConsumerSummary;
import com.roamly.api.product.ProductPurchaseSnapshot;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import org.junit.jupiter.api.Test;

class VoucherOrderConfirmationServiceTest {
    private static final Clock CLOCK = Clock.fixed(
            Instant.parse("2026-10-23T08:00:00Z"), ZoneId.of("Asia/Shanghai"));
    private final TradeAuthorityGateway authorities = mock(TradeAuthorityGateway.class);
    private final VoucherOrderConfirmationMapper orders = mock(VoucherOrderConfirmationMapper.class);
    private final VoucherOrderConfirmationService service =
            new VoucherOrderConfirmationService(authorities, orders, CLOCK);

    @Test
    void calculatesSameAmountsRangeAndPaymentWindowAsMonolith() {
        when(authorities.requireConsumer()).thenReturn(new ConsumerSummary("7", "旅人", null));
        when(authorities.product(31L)).thenReturn(product(3, 8, 500L, 20L, 30L));
        when(orders.sumActivePurchaseQuantity(7L, 31L)).thenReturn(1L);

        var result = service.confirm(31L, 2);

        assertEquals("31", result.productId());
        assertEquals("10", result.shopId());
        assertEquals(2, result.quantity());
        assertEquals(3, result.maxQuantity());
        assertEquals(1000L, result.totalAmount());
        assertEquals(40L, result.merchantSubsidyAmount());
        assertEquals(60L, result.platformDiscountAmount());
        assertEquals(900L, result.payAmount());
        assertEquals(15, java.time.Duration.between(result.serverTime(), result.paymentExpireTime()).toMinutes());
        verify(authorities).requireActiveShop("10");
    }

    @Test
    void rejectsCurrentRangeAndHistoricalPurchaseLimitSeparately() {
        when(authorities.requireConsumer()).thenReturn(new ConsumerSummary("7", null, null));
        when(authorities.product(31L)).thenReturn(product(3, 8, 500L, 0L, 0L));

        BusinessException range = assertThrows(BusinessException.class, () -> service.confirm(31L, 4));
        assertEquals("VOUCHER_PURCHASE_LIMIT_REACHED", range.code());

        when(orders.sumActivePurchaseQuantity(7L, 31L)).thenReturn(2L);
        BusinessException history = assertThrows(BusinessException.class, () -> service.confirm(31L, 2));
        assertEquals("超过每人限购数量", history.getMessage());
    }

    @Test
    void rejectsUnpublishedExpiredAndInvalidDiscountFacts() {
        when(authorities.requireConsumer()).thenReturn(new ConsumerSummary("7", null, null));
        ProductPurchaseSnapshot unpublished = new ProductPurchaseSnapshot("31", "10", "CASH", "套餐", null,
                500L, 0L, 0L, 1, 3, 8, "PENDING", "ON_SALE", null, null,
                "RELATIVE", null, null, 30, 4);
        when(authorities.product(31L)).thenReturn(unpublished);
        BusinessException unavailable = assertThrows(BusinessException.class, () -> service.confirm(31L, 1));
        assertEquals("VOUCHER_PRODUCT_NOT_FOUND", unavailable.code());

        when(authorities.product(31L)).thenReturn(product(3, 8, 500L, 400L, 200L));
        BusinessException discount = assertThrows(BusinessException.class, () -> service.confirm(31L, 1));
        assertEquals("ORDER_DISCOUNT_INVALID", discount.code());
    }

    @Test
    void rejectsAmountOverflowWithStableError() {
        when(authorities.requireConsumer()).thenReturn(new ConsumerSummary("7", null, null));
        when(authorities.product(31L)).thenReturn(product(99, 99, Long.MAX_VALUE, 0L, 0L));
        BusinessException failure = assertThrows(BusinessException.class, () -> service.confirm(31L, 2));
        assertEquals("ORDER_AMOUNT_INVALID", failure.code());
    }

    private ProductPurchaseSnapshot product(Integer limit, Integer stock, Long price,
            Long merchantSubsidy, Long platformDiscount) {
        return new ProductPurchaseSnapshot("31", "10", "CASH", "套餐", null, price,
                merchantSubsidy, platformDiscount, 1, limit, stock, "APPROVED", "ON_SALE",
                null, null, "RELATIVE", null, null, 30, 4);
    }
}
