package com.roamly.merchant.controller;

import com.roamly.merchant.dto.ShopReviewCreateDTO;
import com.roamly.merchant.dto.ShopReviewUpdateDTO;
import com.roamly.merchant.result.ErrorResult;
import com.roamly.merchant.result.PageResult;
import com.roamly.merchant.result.Result;
import com.roamly.merchant.service.ShopReviewService;
import com.roamly.merchant.utils.converter.IdUtils;
import com.roamly.merchant.vo.ShopReviewVO;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 保持单体路径和响应结构的消费者点评入口。 */
@Validated
@RestController
@RequestMapping("/v1/shops/{shopId}/reviews")
@Tag(name = "商户点评")
public class ShopReviewController {
    private final ShopReviewService service;

    public ShopReviewController(ShopReviewService service) { this.service = service; }

    /** 查询活动门店的正常点评。 */
    @GetMapping
    @SecurityRequirements
    @Operation(summary = "查询商户点评", operationId = "listShopReviews")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "查询成功", useReturnTypeSchema = true),
        @ApiResponse(responseCode = "400", description = "ID、分页或排序无效",
                content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "404", description = "门店不存在或已停用",
                content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "500", description = "服务内部错误",
                content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "503", description = "身份或媒体服务不可用",
                content = @Content(schema = @Schema(implementation = ErrorResult.class)))
    })
    public Result<PageResult<ShopReviewVO>> list(
            @Parameter(description = "商户ID", required = true) @PathVariable String shopId,
            @RequestParam(defaultValue = "1") @Min(1) int page,
            @RequestParam(defaultValue = "10") @Min(1) @Max(100) int size,
            @RequestParam(defaultValue = "LATEST") String sort) {
        return Result.ok(service.list(IdUtils.parse(shopId, "shopId"), page, size, sort));
    }

    /** 创建当前消费者的唯一点评。 */
    @PostMapping
    @SecurityRequirement(name = "BearerAuth")
    @Operation(summary = "发布商户点评", operationId = "createShopReview")
    @ApiResponses({
        @ApiResponse(responseCode = "201", description = "创建成功", useReturnTypeSchema = true),
        @ApiResponse(responseCode = "400", description = "请求字段无效",
                content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "401", description = "消费者会话无效",
                content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "403", description = "尚无真实核销资格或媒体越权",
                content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "404", description = "门店或媒体不存在",
                content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "409", description = "点评已存在或媒体状态冲突",
                content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "500", description = "服务内部错误",
                content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "503", description = "依赖服务不可用",
                content = @Content(schema = @Schema(implementation = ErrorResult.class)))
    })
    public ResponseEntity<Result<ShopReviewVO>> create(@PathVariable String shopId,
            @Valid @RequestBody ShopReviewCreateDTO request) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(Result.ok(service.create(IdUtils.parse(shopId, "shopId"), request)));
    }

    /** 完整替换当前消费者点评。 */
    @PutMapping("/me")
    @SecurityRequirement(name = "BearerAuth")
    @Operation(summary = "更新我的商户点评", operationId = "updateMyShopReview")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "更新成功", useReturnTypeSchema = true),
        @ApiResponse(responseCode = "400", description = "请求字段无效",
                content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "401", description = "消费者会话无效",
                content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "404", description = "门店、点评或媒体不存在",
                content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "409", description = "点评或媒体状态冲突",
                content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "500", description = "服务内部错误",
                content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "503", description = "依赖服务不可用",
                content = @Content(schema = @Schema(implementation = ErrorResult.class)))
    })
    public Result<ShopReviewVO> update(@PathVariable String shopId,
            @Valid @RequestBody ShopReviewUpdateDTO request) {
        return Result.ok(service.update(IdUtils.parse(shopId, "shopId"), request));
    }

    /** 幂等逻辑删除当前消费者点评。 */
    @DeleteMapping("/me")
    @SecurityRequirement(name = "BearerAuth")
    @Operation(summary = "删除我的商户点评", operationId = "deleteMyShopReview")
    @ApiResponses({
        @ApiResponse(responseCode = "204", description = "删除成功或点评已不存在"),
        @ApiResponse(responseCode = "400", description = "商户ID无效",
                content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "401", description = "消费者会话无效",
                content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "404", description = "门店不存在或已停用",
                content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "409", description = "点评或媒体状态冲突",
                content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "500", description = "服务内部错误",
                content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "503", description = "依赖服务不可用",
                content = @Content(schema = @Schema(implementation = ErrorResult.class)))
    })
    public ResponseEntity<Void> delete(@PathVariable String shopId) {
        service.delete(IdUtils.parse(shopId, "shopId"));
        return ResponseEntity.noContent().build();
    }
}
