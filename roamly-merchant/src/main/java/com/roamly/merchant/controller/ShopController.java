package com.roamly.merchant.controller;

import com.roamly.merchant.dto.LocationContextDTO;
import com.roamly.merchant.enums.ShopSort;
import com.roamly.merchant.result.PageResult;
import com.roamly.merchant.result.Result;
import com.roamly.merchant.service.LocationService;
import com.roamly.merchant.utils.converter.IdUtils;
import com.roamly.merchant.vo.ShopVO;
import com.roamly.merchant.service.PublicShopService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import lombok.extern.slf4j.Slf4j;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 与单体一致的公开门店详情和筛选入口。 */
@Slf4j
@Validated
@RestController
@RequestMapping("/v1/shops")
@Tag(name = "商户")
public class ShopController {
    private final PublicShopService shops;
    private final LocationService locations;

    public ShopController(PublicShopService shops, LocationService locations) { this.shops = shops; this.locations = locations; }

    @GetMapping("/{shopId}")
    @SecurityRequirements
    @Operation(summary = "商户详情", operationId = "getShop")
    public Result<ShopVO> get(@PathVariable String shopId, @RequestParam(required = false) Double longitude,
            @RequestParam(required = false) Double latitude) {
        log.debug("[公开门店] 查询详情，shopId={}", shopId);
        return Result.ok(shops.get(IdUtils.parse(shopId, "shopId"), longitude, latitude));
    }

    @GetMapping
    @SecurityRequirements
    @Operation(summary = "商户列表", operationId = "listShops")
    public Result<PageResult<ShopVO>> list(
            @RequestParam @NotBlank @Pattern(regexp = "^[A-Za-z0-9_-]{1,16}$") String cityCode,
            @RequestParam(required = false) String typeId,
            @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "POPULAR") ShopSort sort,
            @RequestParam(defaultValue = "1") @Min(1) int page,
            @RequestParam(defaultValue = "10") @Min(1) @Max(100) int size,
            @RequestParam(required = false) String productId,
            @RequestParam(required = false) Double longitude,
            @RequestParam(required = false) Double latitude) {
        String effectiveCity = cityCode;
        if (longitude != null && latitude != null) effectiveCity = locations.resolve(new LocationContextDTO(longitude, latitude, null)).cityCode();
        Long type = typeId == null ? null : IdUtils.parse(typeId, "typeId");
        Long product = productId == null || productId.isBlank() ? null : IdUtils.parse(productId, "productId");
        log.debug("[公开门店] 查询列表，cityCode={},page={},size={}", effectiveCity, page, size);
        return Result.ok(shops.list(effectiveCity, type, keyword, sort.name(), page, size, product, longitude, latitude));
    }
}
