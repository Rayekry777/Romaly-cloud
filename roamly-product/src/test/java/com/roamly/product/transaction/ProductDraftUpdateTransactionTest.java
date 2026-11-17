package com.roamly.product.transaction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.roamly.product.dto.VoucherProductDiscountRuleDTO;
import com.roamly.product.dto.ProductDraftSnapshot;
import com.roamly.product.entity.VoucherProduct;
import com.roamly.product.entity.VoucherProductDiscountRule;
import com.roamly.product.exception.BusinessException;
import com.roamly.product.mapper.VoucherPackageItemMapper;
import com.roamly.product.mapper.VoucherProductCashRuleMapper;
import com.roamly.product.mapper.VoucherProductDetailMapper;
import com.roamly.product.mapper.VoucherProductDiscountRuleMapper;
import com.roamly.product.mapper.VoucherProductMapper;
import com.roamly.product.mapper.VoucherProductMultiUseRuleMapper;
import com.roamly.product.mapper.VoucherProductTagMapper;
import com.roamly.api.merchant.MerchantAuthority;
import com.roamly.product.event.ProductAuditEventStore;
import com.roamly.product.repository.ProductMediaChangeStore;
import java.util.List;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class ProductDraftUpdateTransactionTest {
    private final VoucherProductMapper products = mock(VoucherProductMapper.class);
    private final VoucherPackageItemMapper items = mock(VoucherPackageItemMapper.class);
    private final VoucherProductDetailMapper details = mock(VoucherProductDetailMapper.class);
    private final VoucherProductTagMapper tags = mock(VoucherProductTagMapper.class);
    private final VoucherProductCashRuleMapper cash = mock(VoucherProductCashRuleMapper.class);
    private final VoucherProductDiscountRuleMapper discount = mock(VoucherProductDiscountRuleMapper.class);
    private final VoucherProductMultiUseRuleMapper multi = mock(VoucherProductMultiUseRuleMapper.class);
    private final ProductAuditEventStore audits = mock(ProductAuditEventStore.class);
    private final ProductMediaChangeStore mediaChanges = mock(ProductMediaChangeStore.class);
    private final ProductDraftUpdateTransaction transaction = new ProductDraftUpdateTransaction(
            products, items, details, tags, cash, discount, multi, audits, mediaChanges,
            JsonMapper.builder().findAndAddModules().build());
    private final MerchantAuthority authority = new MerchantAuthority(
            "7", "TENANT", "ACTIVE", "10", List.of("merchant:voucher:manage"));

    @Test
    void atomicallyReplacesFactsThenAppendsAuditAndRecoveryRecord() {
        VoucherProduct locked = new VoucherProduct().setId(31L).setShopId(10L)
                .setProductType("DISCOUNT").setReviewStatus("REJECTED").setVersion(4)
                .setTitle(null).setAvailableStock(3);
        VoucherProduct updated = new VoucherProduct().setId(31L).setShopId(10L)
                .setProductType("DISCOUNT").setReviewStatus("DRAFT").setVersion(5)
                .setTitle("折扣券").setAvailableStock(50);
        when(products.selectOne(any())).thenReturn(locked);
        when(products.update(any(), any())).thenReturn(1);
        when(products.selectById(31L)).thenReturn(updated);
        when(discount.insert(any(VoucherProductDiscountRule.class))).thenReturn(1);
        ProductDraftSnapshot snapshot = snapshot();

        VoucherProduct result = transaction.update(authority, 10L, 31L, 4, snapshot,
                "fingerprint", "operation", "trace");

        assertEquals(5, result.getVersion());
        assertEquals("折扣券", result.getTitle());
        assertEquals(50, result.getAvailableStock());
        assertEquals(4, locked.getVersion());
        verify(products).update(any(), any());
        verify(products).selectById(31L);
        verify(items).delete(any());
        verify(details).delete(any());
        verify(tags).delete(any());
        verify(cash).deleteById(31L);
        verify(discount).deleteById(31L);
        verify(discount).insert(any(VoucherProductDiscountRule.class));
        verify(multi).deleteById(31L);
        verify(audits).appendDraftUpdated(authority, updated, "trace");
        verify(mediaChanges).record(31L, 4, "fingerprint", "operation", "7");
    }

    @Test
    void rollsBackWhenUpdatedSnapshotCannotBeReloaded() {
        VoucherProduct locked = new VoucherProduct().setId(31L).setShopId(10L)
                .setProductType("DISCOUNT").setReviewStatus("DRAFT").setVersion(4);
        when(products.selectOne(any())).thenReturn(locked);
        when(products.update(any(), any())).thenReturn(1);
        when(products.selectById(31L)).thenReturn(null);
        when(discount.insert(any(VoucherProductDiscountRule.class))).thenReturn(1);

        IllegalStateException result = assertThrows(IllegalStateException.class,
                () -> transaction.update(authority, 10L, 31L, 4, snapshot(),
                        "fingerprint", "operation", "trace"));

        assertEquals("Updated voucher product snapshot is unavailable", result.getMessage());
        verify(audits, never()).appendDraftUpdated(any(), any(), anyString());
        verify(mediaChanges, never()).record(any(), any(), anyString(), anyString(), anyString());
    }

    @Test
    void rollsBackWhenReloadedSnapshotDoesNotMatchTargetVersion() {
        VoucherProduct locked = new VoucherProduct().setId(31L).setShopId(10L)
                .setProductType("DISCOUNT").setReviewStatus("DRAFT").setVersion(4);
        VoucherProduct stale = new VoucherProduct().setId(31L).setShopId(10L)
                .setProductType("DISCOUNT").setReviewStatus("DRAFT").setVersion(4);
        when(products.selectOne(any())).thenReturn(locked);
        when(products.update(any(), any())).thenReturn(1);
        when(products.selectById(31L)).thenReturn(stale);
        when(discount.insert(any(VoucherProductDiscountRule.class))).thenReturn(1);

        assertThrows(IllegalStateException.class,
                () -> transaction.update(authority, 10L, 31L, 4, snapshot(),
                        "fingerprint", "operation", "trace"));

        verify(audits, never()).appendDraftUpdated(any(), any(), anyString());
        verify(mediaChanges, never()).record(any(), any(), anyString(), anyString(), anyString());
    }

    @Test
    void rejectsVersionChangeBeforeReplacingChildrenOrWritingAudit() {
        when(products.selectOne(any())).thenReturn(new VoucherProduct().setId(31L).setShopId(10L)
                .setProductType("DISCOUNT").setReviewStatus("DRAFT").setVersion(5));

        BusinessException result = assertThrows(BusinessException.class,
                () -> transaction.update(authority, 10L, 31L, 4, snapshot(),
                        "fingerprint", "operation", "trace"));

        assertEquals("VOUCHER_PRODUCT_VERSION_CONFLICT", result.code());
        verify(items, never()).delete(any());
        verify(audits, never()).appendDraftUpdated(any(), any(), anyString());
        verify(mediaChanges, never()).record(any(), any(), anyString(), anyString(), anyString());
    }

    private ProductDraftSnapshot snapshot() {
        return new ProductDraftSnapshot("折扣券", null, null, List.of(), 900L, 1000L,
                0L, 0L, null, null, null, 50, 2, null, null, null, null, null,
                null, List.of(), List.of(), false, null, false, true, true, List.of(),
                List.of(), List.of(), null,
                new VoucherProductDiscountRuleDTO("九折", "全场", null, "说明"), null);
    }
}
