package com.ray.service.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.ray.entity.VoucherProduct;
import com.ray.exception.BusinessException;
import com.ray.mapper.VoucherPackageItemMapper;
import com.ray.mapper.VoucherProductCashRuleMapper;
import com.ray.mapper.VoucherProductDetailMapper;
import com.ray.mapper.VoucherProductDiscountRuleMapper;
import com.ray.mapper.VoucherProductMapper;
import com.ray.mapper.VoucherProductMultiUseRuleMapper;
import com.ray.mapper.VoucherProductTagMapper;
import com.roamly.api.merchant.MerchantAuthority;
import com.roamly.product.ProductAuditEventStore;
import com.roamly.product.ProductDeletionRecoveryStore;
import java.util.List;
import org.junit.jupiter.api.Test;

class ProductDraftDeletionTransactionTest {
    private final VoucherProductMapper products = mock(VoucherProductMapper.class);
    private final VoucherPackageItemMapper items = mock(VoucherPackageItemMapper.class);
    private final VoucherProductDetailMapper details = mock(VoucherProductDetailMapper.class);
    private final VoucherProductTagMapper tags = mock(VoucherProductTagMapper.class);
    private final VoucherProductCashRuleMapper cash = mock(VoucherProductCashRuleMapper.class);
    private final VoucherProductDiscountRuleMapper discount = mock(VoucherProductDiscountRuleMapper.class);
    private final VoucherProductMultiUseRuleMapper multi = mock(VoucherProductMultiUseRuleMapper.class);
    private final ProductAuditEventStore audit = mock(ProductAuditEventStore.class);
    private final ProductDeletionRecoveryStore recoveries = mock(ProductDeletionRecoveryStore.class);
    private final ProductDraftDeletionTransaction transaction = new ProductDraftDeletionTransaction(
            products, items, details, tags, cash, discount, multi, audit, recoveries);

    @Test
    void deletesAllOwnedFactsAndStoresAuditAndRecoveryInOneTransaction() {
        MerchantAuthority authority = authority();
        VoucherProduct draft = new VoucherProduct().setId(31L).setShopId(10L)
                .setReviewStatus("DRAFT").setVersion(0);
        when(products.selectOne(any())).thenReturn(draft);
        when(products.deleteById(31L)).thenReturn(1);

        transaction.delete(authority, 10L, 31L, "voucher-delete-31", "request-delete");

        verify(items).delete(any());
        verify(details).delete(any());
        verify(tags).delete(any());
        verify(cash).delete(any());
        verify(discount).delete(any());
        verify(multi).delete(any());
        verify(audit).appendDraftDeleted(authority, draft, "request-delete");
        verify(recoveries).record(org.mockito.ArgumentMatchers.eq(31L), any(),
                org.mockito.ArgumentMatchers.eq(new ProductDeletionRecoveryStore.RecoveryPayload(
                        "31", "10", "7", "voucher-delete-31")));
        verify(products).deleteById(31L);
    }

    @Test
    void rejectsPreviouslySubmittedDraftWithoutDeletingFacts() {
        when(products.selectOne(any())).thenReturn(new VoucherProduct().setId(31L).setShopId(10L)
                .setReviewStatus("DRAFT").setSubmittedAt(java.time.LocalDateTime.now()).setVersion(1));

        assertEquals("VOUCHER_PRODUCT_STATE_CONFLICT", assertThrows(BusinessException.class,
                () -> transaction.delete(authority(), 10L, 31L, "voucher-delete-31", "request-delete")).code());

        verify(products, never()).deleteById(31L);
        verifyNoInteractions(audit, recoveries);
    }

    private MerchantAuthority authority() {
        return new MerchantAuthority("7", "TENANT", "ACTIVE", "10", List.of("merchant:voucher:manage"));
    }
}
