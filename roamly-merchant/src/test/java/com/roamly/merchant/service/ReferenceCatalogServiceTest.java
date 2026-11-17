package com.roamly.merchant.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.roamly.merchant.entity.City;
import com.roamly.merchant.entity.ShopType;
import com.roamly.merchant.mapper.CityMapper;
import com.roamly.merchant.mapper.ShopTypeMapper;
import com.roamly.merchant.service.impl.CityServiceImpl;
import com.roamly.merchant.service.impl.ShopTypeServiceImpl;
import java.util.List;
import org.junit.jupiter.api.Test;

class ReferenceCatalogServiceTest {
    @Test
    void mapsEnabledCitiesWithoutExposingDatabaseIds() {
        CityMapper mapper = mock(CityMapper.class);
        when(mapper.selectList(any())).thenReturn(List.of(city(1L, "330100", "杭州", 1, 1)));

        assertThat(new CityServiceImpl(mapper).listEnabled())
                .extracting("code", "name")
                .containsExactly(tuple("330100", "杭州"));
    }

    @Test
    void preservesStringIdsAndBuildsOnlyDirectChildren() {
        ShopTypeMapper mapper = mock(ShopTypeMapper.class);
        when(mapper.selectList(any())).thenReturn(List.of(
                type(1L, null, "美食", 1),
                type(101L, 1L, "餐厅正餐", 3),
                type(2L, null, "休闲娱乐", 2),
                type(201L, 2L, "足疗洗浴", 9)));
        ShopTypeService service = new ShopTypeServiceImpl(mapper);

        assertThat(service.list()).extracting("id", "parentId")
                .containsExactly(tuple("1", null), tuple("101", "1"), tuple("2", null), tuple("201", "2"));
        assertThat(service.tree()).hasSize(2);
        assertThat(service.tree().getFirst().id()).isEqualTo("1");
        assertThat(service.tree().getFirst().children()).extracting("id").containsExactly("101");
    }

    private static City city(Long id, String code, String name, int status, int sort) {
        City city = new City();
        city.setId(id); city.setCode(code); city.setName(name); city.setStatus(status); city.setSort(sort);
        return city;
    }

    private static ShopType type(Long id, Long parentId, String name, int sort) {
        ShopType type = new ShopType();
        type.setId(id); type.setParentId(parentId); type.setName(name); type.setIcon("/icon.svg"); type.setSort(sort);
        return type;
    }
}
