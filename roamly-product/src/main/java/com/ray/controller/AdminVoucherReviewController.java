package com.ray.controller;

import com.ray.dto.PlatformSubsidyUpdateDTO;
import com.ray.enums.VoucherProductType;
import com.ray.enums.VoucherReviewStatus;
import com.ray.result.ErrorResult;
import com.ray.result.PageResult;
import com.ray.result.Result;
import com.ray.service.AdminVoucherReviewService;
import com.ray.utils.converter.IdUtils;
import com.ray.vo.AdminVoucherReviewDetailVO;
import com.ray.vo.AdminVoucherReviewListItemVO;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 管理端团购券审核与补贴接口。 */
@Validated
@RestController
@RequestMapping("/v1/admin/voucher-reviews")
@SecurityRequirement(name = "BearerAuth")
@Tag(name = "管理端团购券审核")
public class AdminVoucherReviewController {
    private final AdminVoucherReviewService service;

    public AdminVoucherReviewController(AdminVoucherReviewService service) {
        this.service = service;
    }

    /** 按审核状态、券型、门店和标题关键词分页查询。 */
    @GetMapping
    @Operation(summary = "分页查询团购券审核", operationId = "listAdminVoucherReviews")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "查询成功", useReturnTypeSchema = true),
        @ApiResponse(responseCode = "400", description = "筛选或分页参数无效",
                content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "401", description = "未登录",
                content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "403", description = "无团购券审核权限",
                content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "503", description = "管理员或门店服务暂不可用",
                content = @Content(schema = @Schema(implementation = ErrorResult.class)))
    })
    public Result<PageResult<AdminVoucherReviewListItemVO>> list(
            @RequestParam(required = false) VoucherReviewStatus status,
            @RequestParam(required = false) VoucherProductType productType,
            @Parameter(description = "字符串门店ID") @RequestParam(required = false) String shopId,
            @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "1") @Min(1) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        return Result.ok(service.list(status, productType, shopId, keyword, page, size));
    }

    /** 返回商品全部规则、媒体、门店与主账号审核信息。 */
    @GetMapping("/{productId}")
    @Operation(summary = "查询团购券审核详情", operationId = "getAdminVoucherReview")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "查询成功", useReturnTypeSchema = true),
        @ApiResponse(responseCode = "400", description = "商品ID无效",
                content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "401", description = "未登录",
                content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "403", description = "无团购券审核权限",
                content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "404", description = "团购券不存在",
                content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "503", description = "管理员、门店或媒体服务暂不可用",
                content = @Content(schema = @Schema(implementation = ErrorResult.class)))
    })
    public Result<AdminVoucherReviewDetailVO> get(
            @Parameter(description = "商品ID") @PathVariable String productId) {
        return Result.ok(service.get(IdUtils.parse(productId, "productId")));
    }

    /** 设置只影响后续订单快照的单份平台补贴。 */
    @PutMapping("/{productId}/platform-subsidy")
    @Operation(summary = "设置单份券的平台补贴", operationId = "updateAdminVoucherPlatformSubsidy")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "设置成功，仅影响新订单", useReturnTypeSchema = true),
        @ApiResponse(responseCode = "400", description = "补贴金额或参数无效",
                content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "401", description = "未登录",
                content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "403", description = "无团购券审核权限",
                content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "404", description = "团购券不存在",
                content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "409", description = "商品版本变化",
                content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "503", description = "管理员认证服务暂不可用",
                content = @Content(schema = @Schema(implementation = ErrorResult.class)))
    })
    public Result<Void> updatePlatformSubsidy(
            @Parameter(description = "商品ID") @PathVariable String productId,
            @Valid @RequestBody PlatformSubsidyUpdateDTO request) {
        service.updatePlatformSubsidy(IdUtils.parse(productId, "productId"), request);
        return Result.ok(null);
    }
}
