package com.ray.controller;

import com.ray.dto.PlatformSubsidyUpdateDTO;
import com.ray.result.ErrorResult;
import com.ray.result.Result;
import com.ray.service.AdminVoucherReviewService;
import com.ray.utils.converter.IdUtils;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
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
