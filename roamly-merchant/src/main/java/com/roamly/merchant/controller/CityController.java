package com.roamly.merchant.controller;

import com.roamly.merchant.result.Result;
import com.roamly.merchant.service.CityService;
import com.roamly.merchant.vo.CityVO;
import io.swagger.v3.oas.annotations.Operation;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/v1/cities")
public class CityController {
    private final CityService cityService;

    public CityController(CityService cityService) {
        this.cityService = cityService;
    }

    @Operation(summary = "查询启用城市")
    @GetMapping
    public Result<List<CityVO>> listCities() {
        return Result.ok(cityService.listEnabled());
    }
}
