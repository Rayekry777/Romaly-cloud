package com.roamly.merchant.controller.internal;

import com.roamly.merchant.service.InternalShopQueryService;

import com.roamly.merchant.result.ErrorResult;
import com.roamly.api.merchant.ShopContentSummary;
import com.roamly.api.merchant.ShopContentAvailability;
import com.roamly.api.merchant.ShopProductSnapshot;
import com.roamly.api.merchant.ShopProductReviewSnapshot;
import com.roamly.api.merchant.ShopTradeAvailability;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.Pattern;
import java.util.List;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 服务身份保护的门店内容摘要查询。 */
@Validated
@RestController
@RequestMapping("/internal/v1/shops")
@Tag(name = "内部门店查询")
@SecurityRequirement(name = "ServiceIdentity")
public class InternalShopController {
    private final InternalShopQueryService service;

    public InternalShopController(InternalShopQueryService service) {
        this.service = service;
    }

    /** 不按门店营业状态过滤的订单摘要。 */
    @GetMapping("/{shopId}/trade-summary")
    @Operation(summary = "查询订单关联门店摘要", operationId = "InternalShopController_tradeSummary")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "门店摘要", useReturnTypeSchema = true),
        @ApiResponse(responseCode = "400", description = "门店ID无效", content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "401", description = "服务身份无效或重放", content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "403", description = "缺少交易读取范围", content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "404", description = "门店不存在", content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "503", description = "防重放存储不可用", content = @Content(schema = @Schema(implementation = ErrorResult.class)))
    })
    public com.roamly.api.merchant.ShopOrderSummary tradeSummary(
            @Parameter(description = "门店ID", required = true)
            @PathVariable @Pattern(regexp = "[1-9][0-9]*") String shopId) {
        return service.tradeSummary(shopId);
    }

    /** 返回动态详情需要的门店字段，停用和关闭门店仍可展示历史关联。 */
    @GetMapping("/{shopId}/content-summary")
    @Operation(summary = "查询动态关联门店摘要", operationId = "InternalShopController_contentSummary")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "门店摘要", useReturnTypeSchema = true),
        @ApiResponse(responseCode = "400", description = "门店ID格式错误",
                content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "401", description = "服务签名无效或重放",
                content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "403", description = "缺少门店内容读取范围",
                content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "404", description = "门店不存在",
                content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "500", description = "服务器内部错误",
                content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "503", description = "服务防重放存储不可用",
                content = @Content(schema = @Schema(implementation = ErrorResult.class)))
    })
    public ShopContentSummary contentSummary(
            @Parameter(description = "门店ID", required = true)
            @PathVariable @Pattern(regexp = "[1-9][0-9]*") String shopId) {
        return service.contentSummary(shopId);
    }

    /** 确认门店存在且营业，供content执行门店列表业务判断。 */
    @GetMapping("/{shopId}/content-availability")
    @Operation(summary = "校验门店动态列表可用性", operationId = "InternalShopController_contentAvailability")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "门店处于营业状态", useReturnTypeSchema = true),
        @ApiResponse(responseCode = "400", description = "门店ID格式错误",
                content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "401", description = "服务签名无效或重放",
                content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "403", description = "缺少门店内容读取范围",
                content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "404", description = "门店不存在或已停用",
                content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "500", description = "服务器内部错误",
                content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "503", description = "服务防重放存储不可用",
                content = @Content(schema = @Schema(implementation = ErrorResult.class)))
    })
    public ShopContentAvailability contentAvailability(
            @Parameter(description = "门店ID", required = true)
            @PathVariable @Pattern(regexp = "[1-9][0-9]*") String shopId) {
        return service.contentAvailability(shopId);
    }

    /** 返回商品公开资格判断所需的门店权威快照。 */
    @GetMapping("/{shopId}/product-snapshot")
    @Operation(summary = "查询商品关联门店快照", operationId = "InternalShopController_productSnapshot")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "门店商品快照", useReturnTypeSchema = true),
        @ApiResponse(responseCode = "400", description = "门店ID格式错误",
                content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "401", description = "服务签名无效或重放",
                content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "403", description = "缺少商品门店读取范围",
                content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "404", description = "门店不存在",
                content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "503", description = "服务防重放存储不可用",
                content = @Content(schema = @Schema(implementation = ErrorResult.class)))
    })
    public ShopProductSnapshot productSnapshot(
            @Parameter(description = "门店ID", required = true)
            @PathVariable @Pattern(regexp = "[1-9][0-9]*") String shopId) {
        return service.productSnapshot(shopId);
    }

    /** 确认门店存在且营业，供trade执行权威购买判断。 */
    @GetMapping("/{shopId}/trade-availability")
    @Operation(summary = "校验门店交易可用性", operationId = "InternalShopController_tradeAvailability")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "门店处于营业状态", useReturnTypeSchema = true),
        @ApiResponse(responseCode = "400", description = "门店ID格式错误",
                content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "401", description = "服务签名无效或重放",
                content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "403", description = "缺少交易门店读取范围",
                content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "404", description = "门店不存在或已停用",
                content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "503", description = "服务防重放存储不可用",
                content = @Content(schema = @Schema(implementation = ErrorResult.class)))
    })
    public ShopTradeAvailability tradeAvailability(
            @Parameter(description = "门店ID", required = true)
            @PathVariable @Pattern(regexp = "[1-9][0-9]*") String shopId) {
        return service.tradeAvailability(shopId);
    }

    /** 批量返回商品审核页面需要的门店与主账号摘要。 */
    @GetMapping("/product-review-snapshots")
    @Operation(summary = "批量查询商品审核门店快照",
            operationId = "InternalShopController_productReviewSnapshots")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "审核门店快照", useReturnTypeSchema = true),
        @ApiResponse(responseCode = "400", description = "门店ID集合无效",
                content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "401", description = "服务签名无效或重放",
                content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "403", description = "缺少商品门店读取范围",
                content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "503", description = "服务防重放存储不可用",
                content = @Content(schema = @Schema(implementation = ErrorResult.class)))
    })
    public List<ShopProductReviewSnapshot> productReviewSnapshots(
            @Parameter(description = "逗号分隔的1至100个门店ID", required = true)
            @RequestParam String shopIds) {
        return service.productReviewSnapshots(shopIds);
    }
}
