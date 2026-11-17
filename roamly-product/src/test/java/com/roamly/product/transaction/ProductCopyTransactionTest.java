package com.roamly.product.transaction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.roamly.product.entity.VoucherPackageItem;
import com.roamly.product.entity.VoucherProduct;
import com.roamly.product.entity.VoucherProductCashRule;
import com.roamly.product.entity.VoucherProductDetail;
import com.roamly.product.entity.VoucherProductDiscountRule;
import com.roamly.product.entity.VoucherProductMultiUseRule;
import com.roamly.product.entity.VoucherProductTag;
import com.roamly.product.mapper.VoucherPackageItemMapper;
import com.roamly.product.mapper.VoucherProductCashRuleMapper;
import com.roamly.product.mapper.VoucherProductDetailMapper;
import com.roamly.product.mapper.VoucherProductDiscountRuleMapper;
import com.roamly.product.mapper.VoucherProductMapper;
import com.roamly.product.mapper.VoucherProductMultiUseRuleMapper;
import com.roamly.product.mapper.VoucherProductTagMapper;
import com.roamly.api.merchant.MerchantAuthority;
import com.roamly.product.event.ProductAuditEventStore;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import tools.jackson.databind.json.JsonMapper;

class ProductCopyTransactionTest {
    @Test
    void copiesSevenProductTablesAndResetsLifecycleFacts() {
        VoucherProductMapper products = mock(VoucherProductMapper.class);
        VoucherPackageItemMapper items = mock(VoucherPackageItemMapper.class);
        VoucherProductDetailMapper details = mock(VoucherProductDetailMapper.class);
        VoucherProductTagMapper tags = mock(VoucherProductTagMapper.class);
        VoucherProductCashRuleMapper cash = mock(VoucherProductCashRuleMapper.class);
        VoucherProductDiscountRuleMapper discount = mock(VoucherProductDiscountRuleMapper.class);
        VoucherProductMultiUseRuleMapper multi = mock(VoucherProductMultiUseRuleMapper.class);
        ProductAuditEventStore audit = mock(ProductAuditEventStore.class);
        ProductCopyTransaction transaction = new ProductCopyTransaction(products, items, details, tags,
                cash, discount, multi, audit, JsonMapper.builder().findAndAddModules().build());
        VoucherProduct source = new VoucherProduct().setId(31L).setShopId(10L).setProductType("CASH")
                .setTitle("原商品").setSubTitle("说明").setDetailMediaIdsJson("[92]")
                .setPriceAmount(4200L).setMarketAmount(5000L).setMerchantSubsidyAmount(100L)
                .setPlatformDiscountAmount(500L).setFaceValueAmount(5000L).setMinimumSpendAmount(5000L)
                .setTotalStock(80).setAvailableStock(12).setSoldCount(68).setPurchaseLimit(2)
                .setUsageRulesJson("[]").setExcludedDatesJson("[]").setReservationRequired(false)
                .setStackable(false).setRefundAnytime(true).setRefundExpired(true)
                .setReviewStatus("APPROVED").setSaleStatus("ON_SALE").setVersion(4);
        when(products.selectOne(any())).thenReturn(source);
        when(products.insert(any(VoucherProduct.class))).thenReturn(1);
        when(items.selectList(any())).thenReturn(List.of(new VoucherPackageItem().setName("套餐")
                .setQuantity(1).setUnit("份").setUnitPriceAmount(5000L).setSortOrder(0)));
        when(details.selectList(any())).thenReturn(List.of(new VoucherProductDetail().setSectionType("NOTICE")
                .setTitle("须知").setContent("内容").setSortOrder(0)));
        when(tags.selectList(any())).thenReturn(List.of(new VoucherProductTag().setText("热销")
                .setIconKey("hot").setColorToken("red").setSortOrder(0)));
        when(cash.selectById(31L)).thenReturn(new VoucherProductCashRule().setFaceValueAmount(5000L)
                .setMinimumSpendAmount(5000L).setDescription("规则"));
        when(items.insert(any(VoucherPackageItem.class))).thenReturn(1);
        when(details.insert(any(VoucherProductDetail.class))).thenReturn(1);
        when(tags.insert(any(VoucherProductTag.class))).thenReturn(1);
        when(cash.insert(any(VoucherProductCashRule.class))).thenReturn(1);
        MerchantAuthority authority = new MerchantAuthority("7", "TENANT", "ACTIVE", "10", List.of());

        VoucherProduct result = transaction.copy(authority, 10L, 31L, 4, 41L,
                191L, List.of(192L), "request-copy");

        assertEquals(41L, result.getId());
        assertEquals("原商品（副本）", result.getTitle());
        assertEquals(0L, result.getPlatformDiscountAmount());
        assertEquals(80, result.getAvailableStock());
        assertEquals(0, result.getSoldCount());
        assertEquals("DRAFT", result.getReviewStatus());
        assertNull(result.getSaleStatus());
        assertEquals("[192]", result.getDetailMediaIdsJson());
        ArgumentCaptor<VoucherProduct> saved = ArgumentCaptor.forClass(VoucherProduct.class);
        verify(products).insert(saved.capture());
        assertEquals(191L, saved.getValue().getCoverMediaId());
        verify(items).insert(any(VoucherPackageItem.class));
        verify(details).insert(any(VoucherProductDetail.class));
        verify(tags).insert(any(VoucherProductTag.class));
        verify(cash).insert(any(VoucherProductCashRule.class));
        verify(audit).appendDraftCopied(authority, result, 31L, "request-copy");
    }
}
