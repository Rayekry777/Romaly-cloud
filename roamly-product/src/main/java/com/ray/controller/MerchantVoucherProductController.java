package com.ray.controller;

import com.ray.dto.MerchantVoucherProductCreateDTO;
import com.ray.dto.MerchantVoucherProductUpdateDTO;
import com.ray.result.ErrorResult;
import com.ray.result.PageResult;
import com.ray.result.Result;
import com.ray.service.MerchantVoucherProductService;
import com.ray.utils.converter.IdUtils;
import com.ray.vo.MerchantVoucherProductVO;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 商户团购券创建、列表和详情接口。 */
@Validated
@RestController
@RequestMapping("/v1/merchant/voucher-products")
@SecurityRequirement(name = "BearerAuth")
@Tag(name = "商户团购券")
public class MerchantVoucherProductController {
    private final MerchantVoucherProductService service;

    public MerchantVoucherProductController(MerchantVoucherProductService service) { this.service = service; }

    /** 分页查询当前门店团购券。 */
    @GetMapping
    @Operation(summary = "查询商户团购券", operationId = "listMerchantVoucherProducts")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "查询成功", useReturnTypeSchema = true),
        @ApiResponse(responseCode = "400", description = "筛选或分页无效",
                content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "401", description = "未登录",
                content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "403", description = "账号或角色无权访问",
                content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "500", description = "服务内部错误",
                content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "503", description = "权威依赖暂不可用",
                content = @Content(schema = @Schema(implementation = ErrorResult.class)))
    })
    public Result<PageResult<MerchantVoucherProductVO>> list(
            @RequestParam(required = false) String reviewStatus,
            @RequestParam(required = false) String productType,
            @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "1") @Min(1) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        return Result.ok(service.list(reviewStatus, productType, keyword, page, size));
    }

    /** 创建券型不可变的空草稿。 */
    @PostMapping
    @Operation(summary = "创建团购券草稿", operationId = "createMerchantVoucherProduct")
    @ApiResponses({
        @ApiResponse(responseCode = "201", description = "创建成功", useReturnTypeSchema = true),
        @ApiResponse(responseCode = "400", description = "券型无效",
                content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "401", description = "未登录",
                content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "403", description = "账号或角色无权访问",
                content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "500", description = "服务内部错误",
                content = @Content(schema = @Schema(implementation = ErrorResult.class)))
    })
    public ResponseEntity<Result<MerchantVoucherProductVO>> create(
            @Valid @RequestBody MerchantVoucherProductCreateDTO request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(Result.ok(service.create(request)));
    }

    /** 查询当前门店团购券完整事实。 */
    @GetMapping("/{productId}")
    @Operation(summary = "查询商户团购券详情", operationId = "getMerchantVoucherProduct")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "查询成功", useReturnTypeSchema = true),
        @ApiResponse(responseCode = "400", description = "商品ID无效",
                content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "401", description = "未登录",
                content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "403", description = "账号或角色无权访问",
                content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "404", description = "商品不存在或不属于当前门店",
                content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "500", description = "服务内部错误",
                content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "503", description = "权威依赖暂不可用",
                content = @Content(schema = @Schema(implementation = ErrorResult.class)))
    })
    public Result<MerchantVoucherProductVO> get(@PathVariable String productId) {
        return Result.ok(service.get(IdUtils.parse(productId, "productId")));
    }

    /** 以完整快照保存当前门店可编辑的团购券草稿。 */
    @PutMapping("/{productId}")
    @Operation(summary = "保存团购券草稿", operationId = "updateMerchantVoucherProduct")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "保存成功", useReturnTypeSchema = true),
        @ApiResponse(responseCode = "400", description = "草稿字段、券型或媒体参数无效",
                content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "401", description = "未登录",
                content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "403", description = "账号或角色无权更新",
                content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "404", description = "商品或媒体不存在",
                content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "409", description = "商品版本、状态或媒体状态冲突",
                content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "503", description = "权威依赖不可用或媒体状态待恢复",
                content = @Content(schema = @Schema(implementation = ErrorResult.class)))
    })
    public Result<MerchantVoucherProductVO> update(@PathVariable String productId,
            @Valid @RequestBody MerchantVoucherProductUpdateDTO request) {
        return Result.ok(service.update(IdUtils.parse(productId, "productId"), request));
    }
}
