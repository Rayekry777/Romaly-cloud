package com.ray.service.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.ray.dto.LocationContextDTO;
import com.ray.entity.City;
import com.ray.entity.District;
import com.ray.exception.BusinessException;
import com.ray.mapper.CityMapper;
import com.ray.mapper.DistrictMapper;
import com.ray.vo.LocationContextVO;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class LocationServiceImplTest {
    private DistrictMapper districtMapper;
    private CityMapper cityMapper;
    private LocationServiceImpl service;

    @BeforeEach
    void setUp() {
        districtMapper = mock(DistrictMapper.class);
        cityMapper = mock(CityMapper.class);
        service = new LocationServiceImpl(districtMapper, cityMapper);
    }

    @Test
    void resolvesNearestSupportedDistrictAndKeepsCoordinateContext() {
        when(districtMapper.selectList(any())).thenReturn(List.of(new District()
                .setCode("630105")
                .setCityCode("630100")
                .setName("城北区")
                .setCenterLongitude(101.749746)
                .setCenterLatitude(36.742782)
                .setServiceRadiusKm(35D)
                .setStatus(1)));
        City city = new City();
        city.setCode("630100");
        city.setName("西宁");
        city.setStatus(1);
        when(cityMapper.selectList(any())).thenReturn(List.of(city));

        LocationContextVO context = service.resolve(new LocationContextDTO(101.749746, 36.742782, 30D));

        assertEquals("630100", context.cityCode());
        assertEquals("630105", context.districtCode());
        assertEquals("西宁 · 城北区", context.locationLabel());
        assertEquals(30D, context.accuracy());
        assertEquals("READY", context.locationStatus());
    }

    @Test
    void rejectsCoordinatesOutsideEveryConfiguredServiceRadius() {
        when(districtMapper.selectList(any())).thenReturn(List.of(new District()
                .setCode("630105")
                .setCityCode("630100")
                .setName("城北区")
                .setCenterLongitude(101.749746)
                .setCenterLatitude(36.742782)
                .setServiceRadiusKm(35D)
                .setStatus(1)));

        BusinessException exception = assertThrows(
                BusinessException.class,
                () -> service.resolve(new LocationContextDTO(0D, 0D, null)));

        assertEquals("LOCATION_CITY_UNSUPPORTED", exception.code());
    }
}
