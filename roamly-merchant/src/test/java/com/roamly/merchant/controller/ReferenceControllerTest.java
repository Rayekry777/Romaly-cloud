package com.roamly.merchant.controller;

import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.roamly.merchant.service.CityService;
import com.roamly.merchant.service.ShopTypeService;
import com.roamly.merchant.vo.CityVO;
import com.roamly.merchant.vo.ShopTypeTreeVO;
import com.roamly.merchant.vo.ShopTypeVO;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class ReferenceControllerTest {
    private final CityService cityService = org.mockito.Mockito.mock(CityService.class);
    private final ShopTypeService shopTypeService = org.mockito.Mockito.mock(ShopTypeService.class);
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.standaloneSetup(
                new CityController(cityService), new ShopTypeController(shopTypeService)).build();
    }

    @Test
    void returnsMonolithCompatibleCityEnvelope() throws Exception {
        when(cityService.listEnabled()).thenReturn(List.of(new CityVO("330100", "杭州")));

        mockMvc.perform(get("/v1/cities"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("OK"))
                .andExpect(jsonPath("$.message").value("操作成功"))
                .andExpect(jsonPath("$.data[0].code").value("330100"))
                .andExpect(jsonPath("$.data[0].name").value("杭州"));
    }

    @Test
    void returnsFlatAndTreeShopTypesWithStringIds() throws Exception {
        ShopTypeVO child = new ShopTypeVO("101", "餐厅正餐", "/icon.svg", 3, "1");
        when(shopTypeService.list()).thenReturn(List.of(child));
        when(shopTypeService.tree()).thenReturn(List.of(
                new ShopTypeTreeVO("1", "美食", "/root.svg", List.of(child))));

        mockMvc.perform(get("/v1/shop-types"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].id").value("101"))
                .andExpect(jsonPath("$.data[0].parentId").value("1"));
        mockMvc.perform(get("/v1/shop-types/tree"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].id").value("1"))
                .andExpect(jsonPath("$.data[0].children[0].id").value("101"));
    }
}
