package com.ray.controller;

import com.ray.result.Result;
import com.ray.service.VoucherProductService;
import com.ray.utils.converter.IdUtils;
import com.ray.vo.VoucherProductDetailVO;
import com.ray.vo.VoucherProductVO;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.Size;
import java.util.List;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Exposes the monolith-compatible public voucher product reads. */
@Validated
@RestController
@Tag(name = "团购商品")
public class VoucherProductController {
    private final VoucherProductService service;

    public VoucherProductController(VoucherProductService service) {
        this.service = service;
    }

    @GetMapping("/v1/shops/{shopId}/voucher-products")
    @SecurityRequirements
    @Operation(summary = "查询商户团购商品", operationId = "listShopVoucherProducts")
    @ApiResponses(@ApiResponse(responseCode = "200", description = "查询成功", useReturnTypeSchema = true))
    public Result<List<VoucherProductVO>> listByShop(
            @Parameter(description = "门店 ID", required = true) @PathVariable String shopId,
            @Parameter(description = "公开接口仅支持 ON_SALE")
            @RequestParam(required = false) @Size(max = 16) String status) {
        return Result.ok(service.listByShop(IdUtils.parse(shopId, "shopId"), status));
    }

    @GetMapping("/v1/voucher-products/{productId}")
    @SecurityRequirements
    @Operation(summary = "查询团购商品详情", operationId = "getVoucherProduct")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "查询成功", useReturnTypeSchema = true),
        @ApiResponse(responseCode = "404", description = "商品不存在或不可公开")})
    public Result<VoucherProductDetailVO> get(
            @Parameter(description = "商品 ID", required = true) @PathVariable String productId) {
        return Result.ok(service.getDetail(IdUtils.parse(productId, "productId")));
    }
}
