package com.roamly.product.controller.internal;

import com.roamly.product.service.ProductShopApplicabilityService;

import com.roamly.product.result.ErrorResult;
import com.roamly.product.utils.converter.IdUtils;
import com.roamly.api.product.ProductShopApplicability;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

/** 只对独立merchant服务身份开放商品真实适用门店。 */
@RestController
@Tag(name = "内部商品适用门店")
@SecurityRequirement(name = "ServiceIdentity")
public class InternalProductShopApplicabilityController {
    private final ProductShopApplicabilityService service;
    public InternalProductShopApplicabilityController(ProductShopApplicabilityService service) { this.service = service; }

    /** 返回原始shop_id关联，不返回Entity或商品经营配置。 */
    @GetMapping("/internal/v1/products/{productId}/applicable-shops")
    @Operation(summary = "读取商品真实适用门店", operationId = "getProductApplicableShops")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "真实关联或空关联", useReturnTypeSchema = true),
        @ApiResponse(responseCode = "400", description = "商品ID无效", content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "401", description = "服务签名无效或请求重放", content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "403", description = "服务范围或请求上下文不允许", content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "503", description = "防重放存储不可用", content = @Content(schema = @Schema(implementation = ErrorResult.class)))})
    public ProductShopApplicability read(@Parameter(description = "商品ID", required = true) @PathVariable String productId) {
        return service.read(IdUtils.parse(productId, "productId"));
    }
}
