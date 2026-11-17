package com.roamly.discovery.service;

import com.roamly.discovery.dto.DiscoveryVoucherRow;
import com.roamly.discovery.dto.DiscoveryShopRow;
import com.roamly.discovery.dto.DiscoveryProjectionPage;
import com.roamly.discovery.result.DiscoveryPage;

import com.roamly.discovery.client.MerchantDiscoveryReferenceGateway;
import com.roamly.discovery.dto.DiscoveryQuery;
import com.roamly.discovery.exception.DiscoveryBusinessException;
import com.roamly.discovery.repository.DiscoveryProjectionRepository;
import com.roamly.discovery.vo.ShopDiscoveryView;
import com.roamly.discovery.vo.ShopVoucherSummaryView;

import com.roamly.api.merchant.DiscoveryLocationReference;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

class ShopDiscoveryServiceTest {
    private final MerchantDiscoveryReferenceGateway merchant = mock(MerchantDiscoveryReferenceGateway.class);
    private final DiscoveryProjectionRepository repository = mock(DiscoveryProjectionRepository.class);
    private ShopDiscoveryService service;

    @BeforeEach
    void setUp() {
        service = new ShopDiscoveryService(merchant, repository,
                Clock.fixed(Instant.parse("2026-11-05T07:00:00Z"), ZoneId.of("Asia/Shanghai")));
        when(merchant.validateCategory(1L, null))
                .thenReturn(new MerchantDiscoveryReferenceGateway.DiscoveryCategory("美食", null));
        when(repository.load(any())).thenReturn(new DiscoveryProjectionPage(List.of(), 0L, Map.of()));
    }

    @Test
    void productionConstructorIsResolvableBySpringWithoutAFalseDefaultConstructor() {
        try (var context = new AnnotationConfigApplicationContext()) {
            context.registerBean(MerchantDiscoveryReferenceGateway.class, () -> merchant);
            context.registerBean(DiscoveryProjectionRepository.class, () -> repository);
            context.register(ShopDiscoveryService.class);
            context.refresh();

            assertNotNull(context.getBean(ShopDiscoveryService.class));
        }
    }

    @Test
    void validationOrderMatchesMonolithBeforeAnyAuthorityOrProjectionRead() {
        DiscoveryBusinessException incomplete = assertThrows(DiscoveryBusinessException.class,
                () -> service.discover("330100", 1L, null, null, "RECOMMENDED", 1, 10, 120D, null));
        assertEquals("INCOMPLETE_COORDINATES", incomplete.code());

        DiscoveryBusinessException invalidSort = assertThrows(DiscoveryBusinessException.class,
                () -> service.discover("330100", 1L, null, null, "recommended", 1, 10, null, null));
        assertEquals("INVALID_SHOP_SORT", invalidSort.code());

        DiscoveryBusinessException noLocation = assertThrows(DiscoveryBusinessException.class,
                () -> service.discover("330100", 1L, null, null, "DISTANCE", 1, 10, null, null));
        assertEquals("DISTANCE_REQUIRES_COORDINATES", noLocation.code());
        verify(merchant, never()).requireEnabledCity(any());
        verify(repository, never()).load(any());
    }

    @Test
    void coordinatesReplaceSubmittedCityAndSupplyDistrictBeforeProjectionRead() {
        when(merchant.resolve(120.1D, 30.2D)).thenReturn(
                new DiscoveryLocationReference("310100", "310101"));

        service.discover("330100", 1L, null, "  咖啡  ", "RECOMMENDED", 2, 10, 120.1D, 30.2D);

        var order = inOrder(merchant, repository);
        order.verify(merchant).validateCategory(1L, null);
        order.verify(merchant).resolve(120.1D, 30.2D);
        order.verify(merchant).requireEnabledCity("310100");
        ArgumentCaptor<DiscoveryQuery> query = ArgumentCaptor.forClass(DiscoveryQuery.class);
        order.verify(repository).load(query.capture());
        assertEquals("310100", query.getValue().cityCode());
        assertEquals("310101", query.getValue().districtCode());
        assertEquals("咖啡", query.getValue().keyword());
        assertEquals(10, query.getValue().offset());
        assertEquals("2026-11-05T15:00", query.getValue().now().toString());
    }

    @Test
    void mapsStringIdsAndSelectsKeywordHotThenDifferentKeywordCheapVoucher() {
        DiscoveryShopRow shop = new DiscoveryShopRow(9L, "门店", 11L, 1L, "美食", "咖啡",
                "a,b", "商圈", "地址", 120D, 30D, 58L, 6, 7, 49, "09:00-21:00", 88.5D, 100L);
        List<DiscoveryVoucherRow> candidates = List.of(
                voucher(101L, 9L, 1000L, 30, false, 4),
                voucher(102L, 9L, 900L, 10, true, 4),
                voucher(103L, 9L, 800L, 8, true, 4),
                voucher(104L, 9L, 700L, 100, false, 4));
        when(repository.load(any())).thenReturn(new DiscoveryProjectionPage(
                List.of(shop), 1L, Map.of(9L, candidates)));

        DiscoveryPage<ShopDiscoveryView> result = service.discover(
                "330100", 1L, null, "券", "SALES", 1, 10, null, null);

        assertEquals("9", result.items().getFirst().shop().id());
        assertEquals("11", result.items().getFirst().shop().typeId());
        assertEquals("1", result.items().getFirst().categoryId());
        assertEquals(100L, result.items().getFirst().soldCount());
        assertEquals(4L, result.items().getFirst().availableVoucherCount());
        assertEquals(List.of("102", "103"), result.items().getFirst().vouchers().stream()
                .map(ShopVoucherSummaryView::id).toList());
    }

    @Test
    void emptyProjectionStillReturnsAuthorityValidatedPageMetadata() {
        DiscoveryPage<ShopDiscoveryView> page = service.discover(
                "330100", 1L, null, "   ", "SCORE", 3, 20, null, null);
        assertEquals(List.of(), page.items());
        assertEquals(3, page.page());
        assertEquals(20, page.size());
        assertEquals(0, page.total());
        ArgumentCaptor<DiscoveryQuery> query = ArgumentCaptor.forClass(DiscoveryQuery.class);
        verify(repository).load(query.capture());
        assertEquals(null, query.getValue().keyword());
    }

    @Test
    void corruptSaleableRankingFieldsFailClosedInsteadOfChangingSelectionRules() {
        DiscoveryVoucherRow invalid = new DiscoveryVoucherRow(1L, 9L, "异常券", "CASH",
                null, 1000L, null, 1, 1, false);
        assertThrows(IllegalStateException.class,
                () -> ShopDiscoveryService.selectVouchers(List.of(invalid)));
    }

    private static DiscoveryVoucherRow voucher(long id, long shopId, long price, int sold,
            boolean match, long available) {
        return new DiscoveryVoucherRow(id, shopId, "券" + id, "CASH", price, price + 100,
                null, sold, available, match);
    }
}
