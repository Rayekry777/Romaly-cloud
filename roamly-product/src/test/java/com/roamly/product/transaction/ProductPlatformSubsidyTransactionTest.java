package com.roamly.product.transaction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.roamly.product.entity.VoucherProduct;
import com.roamly.product.exception.BusinessException;
import com.roamly.product.mapper.VoucherProductMapper;
import com.roamly.api.identity.AdminAuthority;
import com.roamly.product.event.ProductAuditEventStore;
import java.util.List;
import org.junit.jupiter.api.Test;

class ProductPlatformSubsidyTransactionTest {
    private final VoucherProductMapper products = mock(VoucherProductMapper.class);
    private final ProductAuditEventStore audits = mock(ProductAuditEventStore.class);
    private final ProductPlatformSubsidyTransaction transaction =
            new ProductPlatformSubsidyTransaction(products, audits);
    private final AdminAuthority authority =
            new AdminAuthority("7", "PLATFORM_ADMIN", List.of("VOUCHER_REVIEW"));

    @Test
    void updatesOnlyPlatformSubsidyAndVersionThenAppendsAudit() {
        VoucherProduct product = new VoucherProduct().setId(31L).setVersion(3)
                .setPriceAmount(10000L).setMerchantSubsidyAmount(1000L)
                .setPlatformDiscountAmount(500L);
        when(products.selectOne(any())).thenReturn(product);
        when(products.update(isNull(), any())).thenReturn(1);

        transaction.update(authority, 31L, 3, 800L, "request-subsidy");

        assertEquals(800L, product.getPlatformDiscountAmount());
        assertEquals(4, product.getVersion());
        verify(audits).appendPlatformSubsidyUpdated(
                authority, product, "request-subsidy", 500L, 800L);
    }

    @Test
    void rejectsMissingStaleAndCombinedSubsidyWithoutWrite() {
        when(products.selectOne(any())).thenReturn(null);
        assertEquals("VOUCHER_PRODUCT_NOT_FOUND", assertThrows(BusinessException.class,
                () -> transaction.update(authority, 31L, 0, 0, "request")).code());

        VoucherProduct product = new VoucherProduct().setId(31L).setVersion(3)
                .setPriceAmount(10000L).setMerchantSubsidyAmount(1000L);
        when(products.selectOne(any())).thenReturn(product);
        assertEquals("VOUCHER_REVIEW_VERSION_CONFLICT", assertThrows(BusinessException.class,
                () -> transaction.update(authority, 31L, 2, 0, "request")).code());
        assertEquals("INVALID_SUBSIDY_AMOUNT", assertThrows(BusinessException.class,
                () -> transaction.update(authority, 31L, 3, 9001L, "request")).code());
        verify(products, never()).update(isNull(), any());
        verify(audits, never()).appendPlatformSubsidyUpdated(any(), any(), any(), anyLong(), anyLong());
    }
}
