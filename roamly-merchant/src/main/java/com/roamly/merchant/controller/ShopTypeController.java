package com.roamly.merchant.controller;

import com.roamly.merchant.result.Result;
import com.roamly.merchant.service.ShopTypeService;
import com.roamly.merchant.vo.ShopTypeTreeVO;
import com.roamly.merchant.vo.ShopTypeVO;
import io.swagger.v3.oas.annotations.Operation;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/v1/shop-types")
public class ShopTypeController {
    private final ShopTypeService shopTypeService;

    public ShopTypeController(ShopTypeService shopTypeService) {
        this.shopTypeService = shopTypeService;
    }

    @Operation(summary = "查询门店分类")
    @GetMapping
    public Result<List<ShopTypeVO>> list() {
        return Result.ok(shopTypeService.list());
    }

    @Operation(summary = "查询门店分类树")
    @GetMapping("/tree")
    public Result<List<ShopTypeTreeVO>> tree() {
        return Result.ok(shopTypeService.tree());
    }
}
