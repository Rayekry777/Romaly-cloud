package com.roamly.merchant.controller;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.roamly.merchant.exception.BusinessException;
import com.roamly.merchant.exception.GlobalExceptionHandler;
import com.roamly.merchant.result.PageResult;
import com.roamly.merchant.service.LocationService;
import com.roamly.merchant.vo.LocationContextVO;
import com.roamly.merchant.vo.ShopVO;
import com.roamly.merchant.service.PublicShopService;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class ShopControllerTest {
    private final PublicShopService service = mock(PublicShopService.class);
    private final LocationService locations = mock(LocationService.class);
    private MockMvc mvc;
    @BeforeEach void setup() {
        mvc = MockMvcBuilders.standaloneSetup(new ShopController(service, locations))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
    }

    @Test void defaultsMatchMonolithAndBlankProductIsIgnored() throws Exception {
        when(service.list("330100", null, null, "POPULAR", 1, 10, null, null, null)).thenReturn(new PageResult<>(List.of(), 1, 10, 0));
        mvc.perform(get("/v1/shops").param("cityCode", "330100").param("productId", " "))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.page").value(1))
                .andExpect(jsonPath("$.data.size").value(10)).andExpect(jsonPath("$.data.total").value(0));
        verifyNoInteractions(locations);
        assertTrue(ShopController.class.getMethod("list", String.class, String.class, String.class,
                com.roamly.merchant.enums.ShopSort.class, int.class, int.class, String.class, Double.class, Double.class)
                .isAnnotationPresent(SecurityRequirements.class));
    }

    @Test void completeLocationOverridesCityBeforeIdParsingAndKeepsFailurePriority() throws Exception {
        when(locations.resolve(any())).thenReturn(new LocationContextVO("330100", "杭州", null, null, null, null, 120D, 30D, null, "OK"));
        when(service.list("330100", 2L, null, "SCORE", 1, 10, 31L, 120D, 30D)).thenReturn(new PageResult<>(List.of(), 1, 10, 0));
        mvc.perform(get("/v1/shops").param("cityCode", "110100").param("longitude", "120").param("latitude", "30")
                        .param("typeId", "+2").param("productId", "0031").param("sort", "SCORE"))
                .andExpect(status().isOk());
        verify(service).list("330100", 2L, null, "SCORE", 1, 10, 31L, 120D, 30D);
        when(locations.resolve(any())).thenThrow(new BusinessException(400, "LOCATION_CITY_UNSUPPORTED", "当前定位城市暂未开放"));
        mvc.perform(get("/v1/shops").param("cityCode", "330100").param("longitude", "181").param("latitude", "30").param("typeId", "bad"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("LOCATION_CITY_UNSUPPORTED"));
    }

    @Test void malformedParametersAndIdsUseOriginalErrors() throws Exception {
        mvc.perform(get("/v1/shops").param("cityCode", "330100").param("sort", "popular"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_PARAMETER"));
        mvc.perform(get("/v1/shops").param("cityCode", "330100").param("typeId", ""))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_ID"));
        mvc.perform(get("/v1/shops/bad").param("longitude", "120"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_ID"));
        mvc.perform(get("/v1/shops")).andExpect(status().isBadRequest());
        verifyNoInteractions(service, locations);
    }

    @Test void detailReturnsOnlyOriginal14PublicFieldsWithStringIds() throws Exception {
        when(service.get(9007199254740993L, null, null)).thenReturn(new ShopVO("9007199254740993", "门店", "7", "a,b", "商圈", "地址", 120D, 30D,
                88L, 10, 20, 48, "9-21", 12D));
        var result = mvc.perform(get("/v1/shops/9007199254740993"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.id").value("9007199254740993"))
                .andExpect(jsonPath("$.data.typeId").value("7")).andExpect(jsonPath("$.data.images").value("a,b"))
                .andExpect(jsonPath("$.data.merchantAccountId").doesNotExist()).andReturn();
        assertEquals(14, tools.jackson.databind.json.JsonMapper.builder().build().readTree(result.getResponse().getContentAsString()).path("data").size());
    }
}
