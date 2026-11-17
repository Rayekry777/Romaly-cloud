package com.roamly.product.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.roamly.product.entity.VoucherProduct;
import com.roamly.product.enums.VoucherProductType;
import com.roamly.product.enums.VoucherReviewStatus;
import com.roamly.product.enums.VoucherSaleStatus;
import com.roamly.product.exception.BusinessException;
import com.roamly.product.mapper.VoucherPackageItemMapper;
import com.roamly.product.mapper.VoucherProductDetailMapper;
import com.roamly.product.mapper.VoucherProductMapper;
import com.roamly.product.mapper.VoucherProductTagMapper;
import com.roamly.api.merchant.ShopProductReviewSnapshot;
import com.roamly.product.client.ProductMediaGateway;
import com.roamly.product.client.ProductShopGateway;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class AdminVoucherReviewQueryServiceTest {
    private final VoucherProductMapper products = mock(VoucherProductMapper.class);
    private final VoucherPackageItemMapper items = mock(VoucherPackageItemMapper.class);
    private final VoucherProductDetailMapper details = mock(VoucherProductDetailMapper.class);
    private final VoucherProductTagMapper tags = mock(VoucherProductTagMapper.class);
    private final ProductShopGateway shops = mock(ProductShopGateway.class);
    private final ProductMediaGateway media = mock(ProductMediaGateway.class);
    private final Clock clock = Clock.fixed(
            Instant.parse("2026-10-22T04:00:00Z"), ZoneId.of("Asia/Shanghai"));
    private AdminVoucherReviewQueryService service;

    @BeforeEach
    void setUp() {
        service = new AdminVoucherReviewQueryService(products, items, details, tags, shops, media,
                JsonMapper.builder().findAndAddModules().build(), clock);
        when(items.selectList(any())).thenReturn(List.of());
        when(details.selectList(any())).thenReturn(List.of());
        when(tags.selectList(any())).thenReturn(List.of());
    }

    @Test
    void listsWithOneBatchSnapshotAndPreservesEffectiveSaleStatus() {
        VoucherProduct first = product(31L, 9L).setReviewStatus("APPROVED")
                .setSaleStatus("ON_SALE").setAvailableStock(10);
        VoucherProduct second = product(32L, 9L).setReviewStatus("PENDING")
                .setSaleStatus(null).setAvailableStock(10);
        Page<VoucherProduct> page = new Page<VoucherProduct>(1, 20, 2)
                .setRecords(List.of(first, second));
        when(products.selectPage(any(), any())).thenReturn(page);
        when(shops.reviewSnapshots(any())).thenReturn(List.of(shop("ACTIVE")));

        var result = service.list(
                VoucherReviewStatus.PENDING, VoucherProductType.CASH, "9", " 券 ", 1, 20);

        assertEquals(2, result.total());
        assertEquals(VoucherSaleStatus.ON_SALE, result.items().getFirst().saleStatus());
        assertNull(result.items().get(1).saleStatus());
        assertEquals("7", result.items().getFirst().merchantAccountId());
        verify(shops).reviewSnapshots(java.util.Set.of(9L));
    }

    @Test
    void detailCombinesProductShopAndEmptyMediaRules() {
        VoucherProduct product = product(31L, 9L).setReviewStatus("PENDING");
        when(products.selectById(31L)).thenReturn(product);
        when(shops.reviewSnapshots(List.of(9L))).thenReturn(List.of(shop("SUSPENDED")));

        var result = service.get(31L);

        assertEquals("31", result.product().id());
        assertEquals("9", result.shop().id());
        assertEquals("7", result.merchantAccountId());
        assertEquals(List.of(), result.product().packageItems());
        assertNull(result.product().coverMedia());
        assertNull(result.product().cashRule());
        assertNull(result.product().discountRule());
        assertNull(result.product().multiUseRule());
    }

    @Test
    void rejectsInvalidPageAndMissingProduct() {
        assertEquals("INVALID_PAGE", assertThrows(BusinessException.class,
                () -> service.list(null, null, null, null, 0, 20)).code());
        BusinessException missing = assertThrows(BusinessException.class, () -> service.get(99L));
        assertEquals(404, missing.status());
        assertEquals("VOUCHER_PRODUCT_NOT_FOUND", missing.code());
    }

    @Test
    void effectiveSaleStatusUsesAuthoritativeShopAndTime() {
        VoucherProduct product = product(31L, 9L).setReviewStatus("APPROVED")
                .setSaleStatus("ON_SALE").setAvailableStock(10);
        LocalDateTime now = LocalDateTime.of(2026, 10, 22, 12, 0);

        assertEquals(VoucherSaleStatus.ON_SALE,
                AdminVoucherReviewQueryService.effectiveSaleStatus(product, shop("ACTIVE"), now));
        assertEquals(VoucherSaleStatus.SOLD_OUT,
                AdminVoucherReviewQueryService.effectiveSaleStatus(
                        product.setAvailableStock(0), shop("ACTIVE"), now));
        assertNull(AdminVoucherReviewQueryService.effectiveSaleStatus(
                product.setAvailableStock(10), shop("SUSPENDED"), now));
    }

    private VoucherProduct product(long id, long shopId) {
        return new VoucherProduct().setId(id).setShopId(shopId).setProductType("CASH")
                .setTitle("代金券").setSubTitle("审核券").setDetailMediaIdsJson("[]")
                .setPriceAmount(4200L).setMarketAmount(5000L).setMerchantSubsidyAmount(100L)
                .setPlatformDiscountAmount(500L).setFaceValueAmount(5000L)
                .setMinimumSpendAmount(5000L).setTotalStock(100).setAvailableStock(100)
                .setSoldCount(0).setPurchaseLimit(1).setUsageRulesJson("[]")
                .setExcludedDatesJson("[]").setReservationRequired(false).setStackable(false)
                .setRefundAnytime(true).setRefundExpired(true).setReviewStatus("DRAFT").setVersion(3);
    }

    private ShopProductReviewSnapshot shop(String status) {
        return new ShopProductReviewSnapshot(
                "9", "审核门店", "2", "/shop.png", "测试路", 49, status, "7", "主账号");
    }
}
