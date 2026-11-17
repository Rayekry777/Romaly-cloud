package com.roamly.merchant.service;

import com.roamly.merchant.repository.PublicShopRepository;
import com.roamly.merchant.security.PublicShopProductAuthority;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.roamly.merchant.exception.BusinessException;
import com.roamly.merchant.vo.ShopVO;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** 固定筛选、分页顺序与单体详情距离边界。 */
class PublicShopServiceTest {
    private final PublicShopRepository repository = mock(PublicShopRepository.class);
    private final PublicShopProductAuthority products = mock(PublicShopProductAuthority.class);
    private final PublicShopService service = new PublicShopService(repository, products);

    @BeforeEach void enabledCity() { when(repository.cityEnabled("330100")).thenReturn(true); }

    @Test void filtersByAuthoritativeShopBeforeCountAndPage() {
        var base = new PublicShopRepository.Filter("330100", 7L, "%_", null);
        var filtered = new PublicShopRepository.Filter("330100", 7L, "%_", 9L);
        when(repository.count(base)).thenReturn(30L);
        when(products.shopOf(31L)).thenReturn(9L);
        when(repository.count(filtered)).thenReturn(1L);
        when(repository.page(filtered, "SCORE", null, null, 10, 10)).thenReturn(List.of());
        var result = service.list(" 330100 ", 7L, " %_ ", "score", 2, 10, 31L, null, null);
        assertEquals(1, result.total()); assertTrue(result.items().isEmpty());
        var order = inOrder(repository, products);
        order.verify(repository).cityEnabled("330100"); order.verify(repository).count(base);
        order.verify(products).shopOf(31L); order.verify(repository).count(filtered);
        order.verify(repository).page(filtered, "SCORE", null, null, 10, 10);
    }

    @Test void skipsProductWhenLocalCandidatesAreEmpty() {
        assertEquals(0, service.list("330100", null, null, "POPULAR", 1, 10, 31L, null, null).total());
        verifyNoInteractions(products); verify(repository, never()).page(any(), any(), any(), any(), anyLong(), anyInt());
    }

    @Test void missingProductHasNoApplicableShopsAndUnavailableFailsClosed() {
        when(repository.count(any())).thenReturn(4L);
        when(products.shopOf(31L)).thenReturn(null);
        assertEquals(0, service.list("330100", null, null, "POPULAR", 1, 10, 31L, null, null).total());
        when(products.shopOf(31L)).thenThrow(new BusinessException(503, "PRODUCT_AUTHORITY_UNAVAILABLE", "商品服务暂不可用"));
        assertEquals(503, assertThrows(BusinessException.class,
                () -> service.list("330100", null, null, "POPULAR", 1, 10, 31L, null, null)).status());
        verify(repository, never()).page(any(), any(), any(), any(), anyLong(), anyInt());
    }

    @Test void retainsTotalForLargePageAndNeverRequiresProductWithoutFilter() {
        when(repository.count(any())).thenReturn(12L);
        when(repository.page(any(), eq("POPULAR"), isNull(), isNull(), eq(214748364600L), eq(100))).thenReturn(List.of());
        var result = service.list("330100", null, " ", "POPULAR", Integer.MAX_VALUE, 100, null, null, null);
        assertEquals(12, result.total()); verifyNoInteractions(products);
        verify(repository).page(new PublicShopRepository.Filter("330100", null, null, null), "POPULAR", null, null, 214748364600L, 100);
    }

    @Test void cityPrecedesCoordinatesAndDetailCoordinatesPrecedeLookup() {
        assertEquals("CITY_NOT_FOUND", assertThrows(BusinessException.class,
                () -> service.list("missing", null, null, "DISTANCE", 1, 10, null, 181D, null)).code());
        assertEquals("INCOMPLETE_COORDINATES", assertThrows(BusinessException.class,
                () -> service.get(9L, 120D, null)).code());
        verify(repository, never()).findActive(anyLong());
        assertEquals("DISTANCE_REQUIRES_COORDINATES", assertThrows(BusinessException.class,
                () -> service.list("330100", null, null, "DISTANCE", 1, 10, null, null, null)).code());
        assertEquals("INVALID_COORDINATES", assertThrows(BusinessException.class,
                () -> service.get(9L, 181D, 30D)).code());
    }

    @Test void detailHidesMissingAndPreservesFieldsAndHistoricalNullCoordinates() {
        assertEquals("SHOP_NOT_FOUND", assertThrows(BusinessException.class, () -> service.get(9L, null, null)).code());
        var shop = new ShopVO("9007199254740993", "门店", "7", " a.png,b.png ", null, "地址", 0D, 1D,
                90L, null, 3, 48, null, null);
        when(repository.findActive(9L)).thenReturn(shop);
        assertSame(shop, service.get(9L, null, null));
        var distance = service.get(9L, 0D, 0D);
        assertEquals(111194.92664455874D, distance.distance(), 0.00001D);
        assertEquals(shop.images(), distance.images()); assertNull(distance.sold());
        when(repository.findActive(10L)).thenReturn(new ShopVO("10", null, null, null, null, null, null, null, null, null, null, null, null, null));
        assertEquals(0D, service.get(10L, 120D, 30D).distance()); verifyNoInteractions(products);
    }
}
