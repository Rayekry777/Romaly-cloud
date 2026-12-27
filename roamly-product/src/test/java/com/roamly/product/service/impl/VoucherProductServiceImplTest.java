package com.roamly.product.service.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.roamly.product.entity.VoucherPackageItem;
import com.roamly.product.entity.VoucherProduct;
import com.roamly.product.entity.VoucherProductCashRule;
import com.roamly.product.entity.VoucherProductDetail;
import com.roamly.product.entity.VoucherProductDiscountRule;
import com.roamly.product.entity.VoucherProductMultiUseRule;
import com.roamly.product.entity.VoucherProductTag;
import com.roamly.product.exception.BusinessException;
import com.roamly.product.mapper.VoucherPackageItemMapper;
import com.roamly.product.mapper.VoucherProductCashRuleMapper;
import com.roamly.product.mapper.VoucherProductDetailMapper;
import com.roamly.product.mapper.VoucherProductDiscountRuleMapper;
import com.roamly.product.mapper.VoucherProductMapper;
import com.roamly.product.mapper.VoucherProductMultiUseRuleMapper;
import com.roamly.product.mapper.VoucherProductTagMapper;
import com.roamly.api.merchant.ShopProductSnapshot;
import com.roamly.product.client.ProductShopGateway;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class VoucherProductServiceImplTest {
    private final VoucherProductMapper products = mock(VoucherProductMapper.class);
    private final VoucherPackageItemMapper items = mock(VoucherPackageItemMapper.class);
    private final VoucherProductDetailMapper details = mock(VoucherProductDetailMapper.class);
    private final VoucherProductTagMapper tags = mock(VoucherProductTagMapper.class);
    private final VoucherProductCashRuleMapper cashRules = mock(VoucherProductCashRuleMapper.class);
    private final VoucherProductDiscountRuleMapper discountRules = mock(VoucherProductDiscountRuleMapper.class);
    private final VoucherProductMultiUseRuleMapper multiRules = mock(VoucherProductMultiUseRuleMapper.class);
    private final ProductShopGateway shops = mock(ProductShopGateway.class);
    private final Clock clock = Clock.fixed(Instant.parse("2026-06-01T04:00:00Z"), ZoneId.of("Asia/Shanghai"));
    private VoucherProductServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new VoucherProductServiceImpl(products, items, details, tags, cashRules,
                discountRules, multiRules, shops, JsonMapper.builder().findAndAddModules().build(), clock);
        when(items.selectList(any())).thenReturn(List.of());
        when(details.selectList(any())).thenReturn(List.of());
        when(tags.selectList(any())).thenReturn(List.of());
    }

    @Test
    void missingOptionalTableKeepsOriginalProductButOtherSqlErrorsAreReported() {
        when(shops.snapshot(4L)).thenReturn(shop("ACTIVE"));
        when(products.selectById(57190L)).thenReturn(product(57190L, "PACKAGE"));
        when(products.diningFacts(List.of(57190L)))
                .thenThrow(new org.springframework.jdbc.BadSqlGrammarException(
                        "dining", "SELECT", new java.sql.SQLException("missing table", "42S02")))
                .thenThrow(new org.springframework.jdbc.BadSqlGrammarException(
                        "dining", "SELECT", new java.sql.SQLException("syntax", "42000")));
        org.junit.jupiter.api.Assertions.assertNull(service.getDetail(57190L).product().diningFact());
        assertThrows(org.springframework.jdbc.BadSqlGrammarException.class, () -> service.getDetail(57190L));
    }

    @Test
    void diningFactsAreLoadedOnceForVisiblePackagesAndMissingValuesRemainUnknown() {
        when(shops.snapshot(4L)).thenReturn(shop("ACTIVE"));
        var hot = product(57190L, "PACKAGE");
        var other = product(57195L, "PACKAGE");
        var soldOut = product(57200L, "PACKAGE").setAvailableStock(0);
        var cash = product(57201L, "CASH").setFaceValueAmount(2000L);
        when(products.selectList(any())).thenReturn(List.of(hot, other, soldOut, cash));
        var row = new VoucherProductMapper.DiningRow(57190L, 2, 2, "NONE", "HOT", "演示");
        var both = List.of(57190L, 57195L);
        when(products.diningFacts(both)).thenReturn(java.util.Map.of(57190L, row));
        var result = service.listByShop(4L, null);
        assertEquals(3, result.size());
        org.mockito.Mockito.verify(products).diningFacts(both);
        var fact = result.getFirst().diningFact();
        assertEquals(2, fact.minPeople());
        assertEquals(2, fact.maxPeople());
        assertEquals("NONE", fact.spiceLevel());
        assertEquals("HOT", fact.servingTemperature());
        assertEquals("演示", fact.source());
        org.junit.jupiter.api.Assertions.assertNull(result.get(1).diningFact());
        org.junit.jupiter.api.Assertions.assertNull(result.get(2).diningFact());
        when(products.selectById(57190L)).thenReturn(hot);
        when(products.diningFacts(List.of(57190L))).thenReturn(java.util.Map.of(57190L, row));
        assertEquals(fact, service.getDetail(57190L).product().diningFact());
    }

    @Test
    void publicListKeepsOnlyApprovedCurrentlyAvailableProducts() {
        when(shops.snapshot(4L)).thenReturn(shop("ACTIVE"));
        VoucherProduct valid = product(3001L, "CASH").setFaceValueAmount(5000L)
                .setMinimumSpendAmount(10000L);
        VoucherProduct soldOut = product(3002L, "PACKAGE").setAvailableStock(0);
        VoucherProduct scheduled = product(3003L, "PACKAGE")
                .setSaleBeginTime(LocalDateTime.of(2026, 6, 1, 12, 1));
        VoucherProduct ended = product(3004L, "PACKAGE")
                .setSaleEndTime(LocalDateTime.of(2026, 6, 1, 11, 59));
        VoucherProduct offSale = product(3005L, "PACKAGE").setSaleStatus("OFF_SALE");
        when(products.selectList(any())).thenReturn(List.of(valid, soldOut, scheduled, ended, offSale));
        when(cashRules.selectById(3001L)).thenReturn(new VoucherProductCashRule()
                .setProductId(3001L).setFaceValueAmount(5000L).setMinimumSpendAmount(10000L));

        var result = service.listByShop(4L, null);

        assertEquals(1, result.size());
        assertEquals("3001", result.getFirst().id());
        assertEquals("50元代金券", result.getFirst().voucherLabel());
        assertEquals("ON_SALE", result.getFirst().status());
    }

    @Test
    void inactiveShopReturnsEmptyListButMissingShopRemainsNotFound() {
        when(shops.snapshot(4L)).thenReturn(shop("SUSPENDED"));
        assertEquals(List.of(), service.listByShop(4L, "ON_SALE"));

        when(shops.snapshot(5L)).thenThrow(BusinessException.notFound("SHOP_NOT_FOUND", "商户不存在"));
        BusinessException failure = assertThrows(BusinessException.class,
                () -> service.listByShop(5L, null));
        assertEquals("SHOP_NOT_FOUND", failure.code());
    }

    @Test
    void validatesStatusAfterShopLikeMonolith() {
        when(shops.snapshot(4L)).thenReturn(shop("ACTIVE"));
        BusinessException failure = assertThrows(BusinessException.class,
                () -> service.listByShop(4L, "OFF_SALE"));
        assertEquals("INVALID_STATUS", failure.code());
    }

    @Test
    void detailIncludesOrderedFactsAndShopSummary() {
        VoucherProduct product = product(3001L, "MULTI_USE").setTotalUseCount(8)
                .setCoverMediaId(7001L).setValidityType("DAYS_AFTER_PURCHASE").setValidDays(30)
                .setUsageRulesJson("[{\"dayOfWeek\":\"MONDAY\",\"closed\":false,\"periods\":[{\"open\":\"09:00\",\"close\":\"18:00\"}]}]")
                .setExcludedDatesJson("[\"2026-10-01\"]");
        when(products.selectById(3001L)).thenReturn(product);
        when(shops.snapshot(4L)).thenReturn(shop("ACTIVE"));
        when(items.selectList(any())).thenReturn(List.of(new VoucherPackageItem().setId(11L)
                .setName("护理").setQuantity(1).setUnit("次").setUnitPriceAmount(8800L).setSortOrder(1)));
        when(details.selectList(any())).thenReturn(List.of(new VoucherProductDetail().setId(12L)
                .setSectionType("NOTICE").setTitle("须知").setContent("预约使用").setSortOrder(1)));
        when(tags.selectList(any())).thenReturn(List.of(new VoucherProductTag().setId(13L)
                .setText("热门").setIconKey("hot").setSortOrder(1)));
        when(multiRules.selectById(3001L)).thenReturn(new VoucherProductMultiUseRule()
                .setProductId(3001L).setTotalUseCount(8).setUseUnit("次").setDescription("共八次"));

        var result = service.getDetail(3001L);

        assertEquals("3001", result.product().id());
        assertEquals("/v1/voucher-products/3001/media/7001/content", result.product().cover());
        assertEquals("8次卡", result.product().voucherLabel());
        assertEquals(1, result.product().usageRuleRows().size());
        assertEquals(1, result.product().excludedDates().size());
        assertEquals("4", result.shop().id());
        assertEquals("门店", result.shop().name());
    }

    @Test
    void detailHidesEveryUnavailableStateAsProductNotFound() {
        VoucherProduct product = product(3001L, "PACKAGE").setReviewStatus("PENDING");
        when(products.selectById(3001L)).thenReturn(product);
        when(shops.snapshot(4L)).thenReturn(shop("ACTIVE"));
        BusinessException failure = assertThrows(BusinessException.class,
                () -> service.getDetail(3001L));
        assertEquals("VOUCHER_PRODUCT_NOT_FOUND", failure.code());

        when(products.selectById(3002L)).thenReturn(null);
        assertEquals("VOUCHER_PRODUCT_NOT_FOUND", assertThrows(BusinessException.class,
                () -> service.getDetail(3002L)).code());
    }

    private VoucherProduct product(long id, String type) {
        return new VoucherProduct().setId(id).setShopId(4L).setProductType(type)
                .setTitle("公开商品").setPriceAmount(3900L).setMarketAmount(5000L)
                .setAvailableStock(10).setSoldCount(2).setPurchaseLimit(3)
                .setReviewStatus("APPROVED").setSaleStatus("ON_SALE")
                .setUsageRulesJson("[]").setExcludedDatesJson("[]")
                .setReservationRequired(false).setStackable(false)
                .setRefundAnytime(true).setRefundExpired(false);
    }

    private ShopProductSnapshot shop(String status) {
        return new ShopProductSnapshot("4", "门店", "2", "/shop.png", "测试路", 49, status);
    }
}
