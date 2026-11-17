package com.roamly.trade.service;

import com.roamly.trade.dto.VoucherOrderSnapshot;

import com.roamly.trade.repository.TradeVoucherRepository;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.roamly.api.product.ProductPurchaseSnapshot;
import java.time.LocalDateTime;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/** 固定多券金额余数、次卡次数、有效期和订单序号幂等语义。 */
class TradeVoucherIssuerTest {
    private final TradeVoucherRepository repository = mock(TradeVoucherRepository.class);
    private final TradeVoucherIssuer issuer = new TradeVoucherIssuer(repository);

    @Test
    void issuesQuantityVouchersWithExactSplitAndRelativeValidity() {
        when(repository.insert(any())).thenReturn(1);
        LocalDateTime paid = LocalDateTime.of(2026, 10, 25, 10, 30, 15);

        assertTrue(issuer.issue(order(), product(), paid));

        var rows = ArgumentCaptor.forClass(TradeVoucherRepository.IssuedVoucher.class);
        verify(repository, times(2)).insert(rows.capture());
        assertEquals(500L, rows.getAllValues().get(0).saleAmount());
        assertEquals(501L, rows.getAllValues().get(1).saleAmount());
        assertEquals(3, rows.getAllValues().get(0).totalUseCount());
        assertTrue(rows.getAllValues().get(0).refundAnytime());
        assertFalse(rows.getAllValues().get(0).refundExpired());
        assertEquals(paid.plusDays(30), rows.getAllValues().get(1).expireTime());
    }

    @Test
    void fullyIssuedOrderDoesNotRequestAnotherSalesConfirmation() {
        when(repository.countByOrder(31L)).thenReturn(2L);

        assertFalse(issuer.issue(order(), product(), LocalDateTime.now()));

        verify(repository, never()).insert(any());
    }

    private VoucherOrderSnapshot order() {
        return new VoucherOrderSnapshot(31L, 7L, 8L, 10L, "次卡", 2, 500L, 1001L,
                41L, 60L, 900L, "ROAMLY", "DIRECT", "PAID", "NONE",
                LocalDateTime.of(2026, 10, 25, 10, 45), "order-key", "fingerprint",
                LocalDateTime.of(2026, 10, 25, 10, 15), LocalDateTime.of(2026, 10, 25, 10, 30),
                LocalDateTime.of(2026, 10, 25, 10, 30), null, null);
    }

    private ProductPurchaseSnapshot product() {
        return new ProductPurchaseSnapshot("8", "10", "MULTI_USE", "次卡", null,
                500L, 20L, 30L, 3, 5, 8, "APPROVED", "ON_SALE", null, null,
                "DAYS_AFTER_PURCHASE", null, null, 30, true, false, 4);
    }
}
