package com.roamly.merchant.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.roamly.merchant.entity.Shop;
import com.roamly.merchant.entity.MerchantAccount;
import com.roamly.merchant.exception.BusinessException;
import com.roamly.merchant.mapper.MerchantAccountMapper;
import com.roamly.merchant.mapper.ShopMapper;
import java.util.List;
import org.junit.jupiter.api.Test;

class InternalShopQueryServiceTest {
    private final ShopMapper shops = mock(ShopMapper.class);
    private final MerchantAccountMapper accounts = mock(MerchantAccountMapper.class);
    private final InternalShopQueryService service = new InternalShopQueryService(shops, accounts);

    @Test void orderSummaryPreservesRawCoverAndHandlesCommaOnlyImages() {
        var shop = new Shop().setId(99L).setName("停用门店").setStatus("SUSPENDED")
                .setImages(" raw cover ,other").setScore(null);
        when(shops.selectById(99L)).thenReturn(shop);
        assertEquals(" raw cover ", service.tradeSummary("99").cover());
        assertEquals(0, service.tradeSummary("99").score());
        shop.setImages(",,,");
        assertEquals("", service.tradeSummary("99").cover());
        assertEquals("SHOP_NOT_FOUND", assertThrows(BusinessException.class,
                () -> service.tradeSummary("100")).code());
    }

    @Test
    void returnsInactiveShopAndPreservesMonolithSummaryRules() {
        Shop shop = new Shop().setId(9L).setName("历史门店").setTypeId(3L)
                .setImages("  /media/shop/a.png ,/media/shop/b.png")
                .setAddress("西湖区一号").setScore(null).setStatus("CLOSED");
        when(shops.selectById(9L)).thenReturn(shop);

        var result = service.contentSummary("9");

        assertEquals("9", result.id());
        assertEquals("3", result.typeId());
        assertEquals("/media/shop/a.png", result.cover());
        assertEquals(0, result.score());
    }

    @Test
    void returnsNullOptionalFieldsWithoutInventingValues() {
        Shop shop = new Shop().setId(10L).setName("无分类门店")
                .setImages(" ,/media/shop/b.png").setStatus("SUSPENDED").setScore(49);
        when(shops.selectById(10L)).thenReturn(shop);

        var result = service.contentSummary("10");

        assertNull(result.typeId());
        assertNull(result.cover());
        assertNull(result.address());
        assertEquals(49, result.score());
    }

    @Test
    void distinguishesInvalidAndMissingShop() {
        BusinessException invalid = assertThrows(BusinessException.class,
                () -> service.contentSummary("9999999999999999999"));
        assertEquals("INVALID_ID", invalid.code());
        BusinessException missing = assertThrows(BusinessException.class,
                () -> service.contentSummary("11"));
        assertEquals("SHOP_NOT_FOUND", missing.code());
        assertEquals(404, missing.status());
    }

    @Test
    void availabilityRequiresActiveShop() {
        when(shops.selectById(12L)).thenReturn(new Shop().setId(12L).setStatus("ACTIVE"));
        when(shops.selectById(13L)).thenReturn(new Shop().setId(13L).setStatus("SUSPENDED"));

        assertEquals("12", service.contentAvailability("12").id());
        BusinessException inactive = assertThrows(BusinessException.class,
                () -> service.contentAvailability("13"));
        assertEquals(404, inactive.status());
        assertEquals("SHOP_NOT_FOUND", inactive.code());
        BusinessException missing = assertThrows(BusinessException.class,
                () -> service.contentAvailability("14"));
        assertEquals("SHOP_NOT_FOUND", missing.code());
    }

    @Test
    void productSnapshotPreservesStatusAndDisplayFields() {
        Shop shop = new Shop().setId(15L).setName("商品门店").setTypeId(8L)
                .setImages("/cover.png,/second.png").setAddress("测试路 15 号")
                .setScore(47).setStatus("SUSPENDED");
        when(shops.selectById(15L)).thenReturn(shop);

        var result = service.productSnapshot("15");

        assertEquals("15", result.id());
        assertEquals("8", result.typeId());
        assertEquals("/cover.png", result.cover());
        assertEquals(47, result.score());
        assertEquals("SUSPENDED", result.status());
    }

    @Test
    void tradeAvailabilityRequiresActiveShopAndReturnsNoDisplayFields() {
        when(shops.selectById(21L)).thenReturn(new Shop().setId(21L).setStatus("ACTIVE").setName("不应返回"));
        when(shops.selectById(22L)).thenReturn(new Shop().setId(22L).setStatus("CLOSED"));

        assertEquals("21", service.tradeAvailability("21").shopId());
        BusinessException inactive = assertThrows(BusinessException.class,
                () -> service.tradeAvailability("22"));
        assertEquals("SHOP_NOT_FOUND", inactive.code());
        assertEquals(404, inactive.status());
    }

    @Test
    void batchesReviewSnapshotsAndIncludesOnlyTenantAccount() {
        when(shops.selectBatchIds(org.mockito.ArgumentMatchers.anyCollection())).thenReturn(List.of(
                new Shop().setId(16L).setName("二店").setStatus("ACTIVE").setScore(48),
                new Shop().setId(15L).setName("一店").setStatus("SUSPENDED").setScore(47)));
        when(accounts.selectList(org.mockito.ArgumentMatchers.any())).thenReturn(List.of(
                new MerchantAccount().setId(81L).setShopId(15L).setRole("TENANT").setNickname("主账号")));

        var result = service.productReviewSnapshots("15,16");

        assertEquals(List.of("15", "16"), result.stream().map(value -> value.id()).toList());
        assertEquals("81", result.getFirst().merchantAccountId());
        assertEquals("主账号", result.getFirst().merchantName());
        assertNull(result.get(1).merchantAccountId());
    }
}
