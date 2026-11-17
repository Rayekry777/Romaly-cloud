package com.roamly.product.transaction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.roamly.product.entity.VoucherProduct;
import com.roamly.product.enums.VoucherProductType;
import com.roamly.product.mapper.VoucherProductMapper;
import com.roamly.api.merchant.MerchantAuthority;
import com.roamly.product.event.ProductAuditEventStore;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class ProductDraftTransactionTest {
    private final VoucherProductMapper products = mock(VoucherProductMapper.class);
    private final ProductAuditEventStore auditEvents = mock(ProductAuditEventStore.class);
    private final ProductDraftTransaction transaction = new ProductDraftTransaction(products, auditEvents);
    private final MerchantAuthority authority = new MerchantAuthority("7", "TENANT", "ACTIVE", "10",
            List.of("merchant:voucher:manage"));

    @Test
    void writesAllMonolithDefaultsBeforeAuditOutbox() {
        ArgumentCaptor<VoucherProduct> inserted = ArgumentCaptor.forClass(VoucherProduct.class);
        when(products.insert(inserted.capture())).thenAnswer(invocation -> {
            invocation.getArgument(0, VoucherProduct.class).setId(41L);
            return 1;
        });

        VoucherProduct result = transaction.create(authority, 10L, VoucherProductType.MULTI_USE, "request-1");

        assertEquals(41L, result.getId());
        assertEquals("MULTI_USE", inserted.getValue().getProductType());
        assertEquals(0, inserted.getValue().getTotalStock());
        assertEquals(0, inserted.getValue().getAvailableStock());
        assertEquals(0, inserted.getValue().getPurchaseLimit());
        assertEquals("DRAFT", inserted.getValue().getReviewStatus());
        assertEquals("[]", inserted.getValue().getDetailMediaIdsJson());
        verify(auditEvents).appendDraftCreated(authority, result, "request-1");
    }

    @Test
    void failedInsertDoesNotAppendAudit() {
        when(products.insert(any(VoucherProduct.class))).thenReturn(0);

        assertThrows(IllegalStateException.class,
                () -> transaction.create(authority, 10L, VoucherProductType.CASH, "request-2"));

        verify(auditEvents, never()).appendDraftCreated(any(MerchantAuthority.class),
                any(VoucherProduct.class), any(String.class));
    }
}
