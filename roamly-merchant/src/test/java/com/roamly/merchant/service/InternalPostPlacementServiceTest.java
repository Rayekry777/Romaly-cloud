package com.roamly.merchant.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.roamly.merchant.entity.Shop;
import com.roamly.merchant.exception.BusinessException;
import com.roamly.merchant.mapper.CityMapper;
import com.roamly.merchant.mapper.ShopMapper;
import com.roamly.merchant.vo.LocationContextVO;
import org.junit.jupiter.api.Test;

class InternalPostPlacementServiceTest {
    private final ShopMapper shops = mock(ShopMapper.class);
    private final CityMapper cities = mock(CityMapper.class);
    private final LocationService locations = mock(LocationService.class);
    private final InternalPostPlacementService service =
            new InternalPostPlacementService(shops, cities, locations);

    @Test
    void normalPostUsesEnabledPreferenceOrCoordinateResolution() {
        when(cities.selectCount(any())).thenReturn(1L);
        var preference = service.resolve(false, "310100", null, null, null, "用户位置");
        assertEquals("310100", preference.cityCode());
        assertNull(preference.shopId());
        assertEquals("用户位置", preference.locationLabel());

        when(locations.resolve(any())).thenReturn(new LocationContextVO(
                "330100", "杭州", "330106", "西湖", null, "杭州 · 西湖",
                120.1, 30.2, null, "READY"));
        var coordinate = service.resolve(false, "310100", null, 120.1, 30.2, "忽略");
        assertEquals("330106", coordinate.districtCode());
        assertEquals("杭州 · 西湖", coordinate.locationLabel());
    }

    @Test
    void shopVisitRequiresActiveShopWithValidRegion() {
        Shop active = new Shop().setId(9L).setStatus("ACTIVE").setCityCode("310100")
                .setDistrictCode("310101").setAddress("地址");
        when(shops.selectById(9L)).thenReturn(active);
        when(cities.selectCount(any())).thenReturn(1L);
        var result = service.resolve(true, null, "9", null, null, null);
        assertEquals("9", result.shopId());
        assertEquals("310101", result.districtCode());

        active.setStatus("SUSPENDED");
        BusinessException error = assertThrows(BusinessException.class,
                () -> service.resolve(true, null, "9", null, null, null));
        assertEquals("SHOP_NOT_FOUND", error.code());
    }

    @Test
    void contentCityRequiresEnabledAuthorityFact() {
        when(cities.selectCount(any())).thenReturn(1L, 0L);
        assertEquals("310100", service.requireEnabledCity("310100").code());
        BusinessException error = assertThrows(BusinessException.class,
                () -> service.requireEnabledCity("999999"));
        assertEquals(404, error.status());
        assertEquals("CITY_NOT_FOUND", error.code());
    }
}
