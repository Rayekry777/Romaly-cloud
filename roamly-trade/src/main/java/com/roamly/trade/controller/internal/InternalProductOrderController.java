package com.roamly.trade.controller.internal;

import com.roamly.trade.service.ProductOrderFactService;
import com.roamly.trade.result.TradeErrorResult;

import com.roamly.api.trade.ProductOrderExistence;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.Positive;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 仅向受信product服务提供商品订单存在性。 */
@Validated
@RestController
@RequestMapping("/internal/v1/products")
@SecurityRequirement(name = "ServiceIdentity")
@Tag(name = "内部商品订单事实")
@ApiResponses({
    @ApiResponse(responseCode = "200", description = "返回权威订单存在性", useReturnTypeSchema = true),
    @ApiResponse(responseCode = "400", description = "商品ID格式无效",
            content = @Content(schema = @Schema(implementation = TradeErrorResult.class))),
    @ApiResponse(responseCode = "401", description = "服务身份无效或请求重放",
            content = @Content(schema = @Schema(implementation = TradeErrorResult.class))),
    @ApiResponse(responseCode = "403", description = "调用方、能力范围或请求上下文不允许",
            content = @Content(schema = @Schema(implementation = TradeErrorResult.class))),
    @ApiResponse(responseCode = "503", description = "服务身份防重放存储不可用",
            content = @Content(schema = @Schema(implementation = TradeErrorResult.class)))})
public class InternalProductOrderController {
    private final ProductOrderFactService service;

    public InternalProductOrderController(ProductOrderFactService service) {
        this.service = service;
    }

    /** 查询指定商品是否已经产生订单。 */
    @GetMapping("/{productId}/order-existence")
    @Operation(summary = "查询商品订单存在性", operationId = "getProductOrderExistence")
    public ProductOrderExistence query(
            @Parameter(description = "商品ID") @PathVariable @Positive Long productId) {
        return service.query(productId);
    }
}
