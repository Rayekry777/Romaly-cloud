package com.roamly.discovery.controller;

import com.roamly.discovery.exception.DiscoveryBusinessException;
import com.roamly.discovery.result.DiscoveryPage;
import com.roamly.discovery.result.DiscoveryResult;
import com.roamly.discovery.service.ShopDiscoveryService;
import com.roamly.discovery.vo.ShopDiscoveryView;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Public category-based shop discovery endpoint. */
@RestController
@Validated
@Tag(name = "店铺发现")
public class ShopDiscoveryController {
    private final ShopDiscoveryService service;

    public ShopDiscoveryController(ShopDiscoveryService service) {
        this.service = service;
    }

    @GetMapping("/v1/shops/discovery")
    @SecurityRequirements
    @Operation(summary = "按分类发现店铺与两张可售券",
            operationId = "ShopDiscoveryController_discover")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "查询成功", useReturnTypeSchema = true),
            @ApiResponse(responseCode = "400", description = "分类、分页或定位参数无效"),
            @ApiResponse(responseCode = "404", description = "城市未开放"),
            @ApiResponse(responseCode = "500", description = "服务异常"),
            @ApiResponse(responseCode = "503", description = "商户权威数据暂不可用")
    })
    public DiscoveryResult<DiscoveryPage<ShopDiscoveryView>> discover(
            @RequestParam @NotBlank String cityCode,
            @Parameter(description = "一级分类 ID：1 美食，2 休闲娱乐") @RequestParam String categoryId,
            @Parameter(description = "可选二级分类 ID") @RequestParam(required = false) String typeId,
            @RequestParam(required = false) @Size(max = 100) String keyword,
            @RequestParam(defaultValue = "RECOMMENDED") String sort,
            @RequestParam(defaultValue = "1") @Min(1) @Max(1000000) int page,
            @RequestParam(defaultValue = "10") @Min(1) @Max(100) int size,
            @RequestParam(required = false) Double longitude,
            @RequestParam(required = false) Double latitude) {
        return DiscoveryResult.ok(service.discover(cityCode, parseId(categoryId, "categoryId"),
                typeId == null ? null : parseId(typeId, "typeId"), keyword, sort, page, size,
                longitude, latitude));
    }

    static long parseId(String value, String field) {
        try {
            long id = Long.parseLong(value);
            if (id > 0) {
                return id;
            }
        } catch (NumberFormatException ignored) {
            // Stable public error below.
        }
        throw DiscoveryBusinessException.badRequest("INVALID_ID", field + "必须是正整数字符串");
    }
}
