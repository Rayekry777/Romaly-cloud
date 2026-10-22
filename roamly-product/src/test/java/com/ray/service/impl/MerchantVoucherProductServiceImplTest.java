package com.ray.service.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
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
import com.roamly.api.platform.BusinessMediaSummary;
import com.roamly.api.platform.VoucherMediaSnapshot;
import com.roamly.product.ProductMediaGateway;
import com.roamly.product.ProductMerchantAuthorityService;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class MerchantVoucherProductServiceImplTest {
    private final VoucherProductMapper products = mock(VoucherProductMapper.class);
    private final VoucherPackageItemMapper items = mock(VoucherPackageItemMapper.class);
    private final VoucherProductDetailMapper details = mock(VoucherProductDetailMapper.class);
    private final VoucherProductTagMapper tags = mock(VoucherProductTagMapper.class);
    private final VoucherProductCashRuleMapper cash = mock(VoucherProductCashRuleMapper.class);
    private final VoucherProductDiscountRuleMapper discount = mock(VoucherProductDiscountRuleMapper.class);
    private final VoucherProductMultiUseRuleMapper multi = mock(VoucherProductMultiUseRuleMapper.class);
    private final ProductMerchantAuthorityService authorities = mock(ProductMerchantAuthorityService.class);
    private final ProductMediaGateway media = mock(ProductMediaGateway.class);
    private MerchantVoucherProductServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new MerchantVoucherProductServiceImpl(products, items, details, tags, cash, discount, multi,
                authorities, media, JsonMapper.builder().findAndAddModules().build());
        when(items.selectList(any())).thenReturn(List.of());
        when(details.selectList(any())).thenReturn(List.of());
        when(tags.selectList(any())).thenReturn(List.of());
        when(media.summaries(anyLong(), any(), anyList()))
                .thenReturn(new VoucherMediaSnapshot(null, List.of()));
    }

    @Test
    void listsOnlyTheAuthoritativeMerchantShopAndKeepsMerchantFacts() {
        when(authorities.current()).thenReturn(authority("TENANT", "ACTIVE", "10"));
        Page<VoucherProduct> page = new Page<VoucherProduct>(1, 20, 1)
                .setRecords(List.of(product(31L, 10L)));
        when(products.selectPage(any(), any())).thenReturn(page);

        var result = service.list("draft", "cash", " 代金 ", 1, 20);

        assertEquals(1, result.total());
        assertEquals("31", result.items().getFirst().id());
        assertEquals("10", result.items().getFirst().shopId());
        assertEquals("草稿", result.items().getFirst().reviewStatusLabel());
        assertEquals(500L, result.items().getFirst().platformDiscountAmount());
    }

    @Test
    void returnsMediaInProductOrderAndHidesCrossShopProducts() {
        when(authorities.current()).thenReturn(authority("MANAGER", "ACTIVE", "10"));
        VoucherProduct product = product(31L, 10L).setCoverMediaId(91L)
                .setDetailMediaIdsJson("[93,92]");
        when(products.selectById(31L)).thenReturn(product);
        when(media.summaries(31L, "91", List.of("93", "92")))
                .thenReturn(new VoucherMediaSnapshot(summary("91", "VOUCHER_COVER"),
                        List.of(summary("93", "VOUCHER_DETAIL"), summary("92", "VOUCHER_DETAIL"))));

        var result = service.get(31L);

        assertEquals("91", result.coverMedia().id());
        assertEquals(List.of("93", "92"), result.detailMedia().stream().map(value -> value.id()).toList());
        when(products.selectById(32L)).thenReturn(product(32L, 11L));
        assertEquals("VOUCHER_PRODUCT_NOT_FOUND",
                assertThrows(BusinessException.class, () -> service.get(32L)).code());
    }

    @Test
    void rejectsInactiveAndVerifierAccountsBeforeReadingProductData() {
        when(authorities.current()).thenReturn(authority("TENANT", "DISABLED", "10"));
        assertEquals("MERCHANT_ACTIVATION_REQUIRED",
                assertThrows(BusinessException.class, () -> service.get(31L)).code());
        when(authorities.current()).thenReturn(authority("VERIFIER", "ACTIVE", "10"));
        assertEquals("MERCHANT_FORBIDDEN",
                assertThrows(BusinessException.class, () -> service.get(31L)).code());
        verify(products, never()).selectById(anyLong());
    }

    @Test
    void rejectsInvalidFiltersAndPageBounds() {
        when(authorities.current()).thenReturn(authority("TENANT", "ACTIVE", "10"));
        assertEquals("INVALID_ARGUMENT", assertThrows(BusinessException.class,
                () -> service.list("unknown", null, null, 1, 20)).code());
        assertEquals("INVALID_PAGE", assertThrows(BusinessException.class,
                () -> service.list(null, null, null, 0, 20)).code());
    }

    private MerchantAuthority authority(String role, String status, String shopId) {
        return new MerchantAuthority("7", role, status, shopId, List.of("merchant:voucher:manage"));
    }

    private VoucherProduct product(long id, long shopId) {
        return new VoucherProduct().setId(id).setShopId(shopId).setProductType("CASH")
                .setTitle("代金券").setDetailMediaIdsJson("[]").setPriceAmount(4200L)
                .setMarketAmount(5000L).setMerchantSubsidyAmount(100L).setPlatformDiscountAmount(500L)
                .setFaceValueAmount(5000L).setMinimumSpendAmount(5000L).setTotalStock(100)
                .setAvailableStock(100).setSoldCount(0).setPurchaseLimit(1).setUsageRulesJson("[]")
                .setExcludedDatesJson("[]").setReservationRequired(false).setStackable(false)
                .setRefundAnytime(true).setRefundExpired(true).setReviewStatus("DRAFT").setVersion(0);
    }

    private BusinessMediaSummary summary(String id, String purpose) {
        return new BusinessMediaSummary(id, purpose, purpose, id + ".png", "image/png", 2, 320, 320,
                "/v1/merchant/business-media/images/" + id + "/content", null);
    }
}
