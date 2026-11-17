package com.roamly.merchant.controller.internal;

import com.roamly.merchant.dto.LocationContextDTO;
import com.roamly.merchant.service.CityService;
import com.roamly.merchant.service.LocationService;
import com.roamly.merchant.service.ShopTypeService;
import com.roamly.api.merchant.DiscoveryCityReference;
import com.roamly.api.merchant.DiscoveryLocationReference;
import com.roamly.api.merchant.DiscoveryShopTypeReference;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import java.util.List;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Discovery-only authority reads with no caller token, transaction, or business entity. */
@RestController
@Validated
@Tag(name = "内部店铺发现引用")
@SecurityRequirement(name = "ServiceIdentity")
public class InternalDiscoveryReferenceController {
    private final CityService cities;
    private final ShopTypeService shopTypes;
    private final LocationService locations;

    public InternalDiscoveryReferenceController(CityService cities, ShopTypeService shopTypes,
            LocationService locations) {
        this.cities = cities;
        this.shopTypes = shopTypes;
        this.locations = locations;
    }

    @GetMapping("/internal/v1/discovery/cities")
    @Operation(summary = "查询发现业务启用城市", operationId = "InternalDiscoveryReferenceController_cities")
    @ApiResponses({@ApiResponse(responseCode = "200", description = "查询成功", useReturnTypeSchema = true),
            @ApiResponse(responseCode = "401", description = "服务身份无效或重放"),
            @ApiResponse(responseCode = "403", description = "服务范围不允许"),
            @ApiResponse(responseCode = "503", description = "身份存储或城市查询不可用")})
    public List<DiscoveryCityReference> cities() {
        return cities.listEnabled().stream().map(city -> new DiscoveryCityReference(city.code())).toList();
    }

    @GetMapping("/internal/v1/discovery/shop-types")
    @Operation(summary = "查询发现业务门店分类树", operationId = "InternalDiscoveryReferenceController_shopTypes")
    @ApiResponses({@ApiResponse(responseCode = "200", description = "查询成功", useReturnTypeSchema = true),
            @ApiResponse(responseCode = "401", description = "服务身份无效或重放"),
            @ApiResponse(responseCode = "403", description = "服务范围不允许"),
            @ApiResponse(responseCode = "503", description = "身份存储或分类查询不可用")})
    public List<DiscoveryShopTypeReference> shopTypes() {
        return shopTypes.tree().stream().map(root -> new DiscoveryShopTypeReference(
                root.id(), root.name(), null, root.children().stream()
                        .map(child -> new DiscoveryShopTypeReference(
                                child.id(), child.name(), child.parentId(), List.of()))
                        .toList())).toList();
    }

    @GetMapping("/internal/v1/discovery/location-context")
    @Operation(summary = "解析发现业务定位上下文",
            operationId = "InternalDiscoveryReferenceController_locationContext")
    @ApiResponses({@ApiResponse(responseCode = "200", description = "解析成功", useReturnTypeSchema = true),
            @ApiResponse(responseCode = "400", description = "坐标无效"),
            @ApiResponse(responseCode = "401", description = "服务身份无效或重放"),
            @ApiResponse(responseCode = "403", description = "服务范围不允许"),
            @ApiResponse(responseCode = "503", description = "身份存储或定位查询不可用")})
    public DiscoveryLocationReference locationContext(
            @Parameter(required = true) @RequestParam @DecimalMin("-180.0") @DecimalMax("180.0")
                    Double longitude,
            @Parameter(required = true) @RequestParam @DecimalMin("-90.0") @DecimalMax("90.0")
                    Double latitude) {
        var context = locations.resolve(new LocationContextDTO(longitude, latitude, null));
        return new DiscoveryLocationReference(context.cityCode(), context.districtCode());
    }
}
