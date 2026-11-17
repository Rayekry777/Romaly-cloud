package com.roamly.trade.controller;

import com.roamly.trade.service.RedemptionDetailQueryService;
import com.roamly.trade.service.RedemptionListQueryService;

import com.roamly.trade.result.ErrorResult;
import com.roamly.trade.result.PageResult;
import com.roamly.trade.result.Result;
import com.roamly.trade.utils.converter.IdUtils;
import com.roamly.trade.vo.VoucherRedemptionVO;
import io.swagger.v3.oas.annotations.*;
import io.swagger.v3.oas.annotations.media.*;
import io.swagger.v3.oas.annotations.responses.*;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.*;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.*;

/** 管理端核销审计查询，实时验证TRADE_READ权限。 */
@RestController @Slf4j @Tag(name = "管理端核销审计") @SecurityRequirement(name = "BearerAuth")
@ApiResponses({
    @ApiResponse(responseCode = "200",description = "核销审计结果",useReturnTypeSchema = true),
    @ApiResponse(responseCode = "400",description = "核销ID或分页无效",content = @Content(schema = @Schema(implementation = ErrorResult.class))),
    @ApiResponse(responseCode = "401",description = "管理员会话失效",content = @Content(schema = @Schema(implementation = ErrorResult.class))),
    @ApiResponse(responseCode = "403",description = "无TRADE_READ或需先改密",content = @Content(schema = @Schema(implementation = ErrorResult.class))),
    @ApiResponse(responseCode = "404",description = "核销记录不存在",content = @Content(schema = @Schema(implementation = ErrorResult.class))),
    @ApiResponse(responseCode = "503",description = "身份或资金权威服务不可用",content = @Content(schema = @Schema(implementation = ErrorResult.class)))})
public class AdminRedemptionQueryController {
    private final RedemptionDetailQueryService details;
    private final RedemptionListQueryService lists;
    public AdminRedemptionQueryController(RedemptionDetailQueryService details,RedemptionListQueryService lists) { this.details=details; this.lists=lists; }
    /** 核销时间与ID倒序返回全域审计分页。 */
    @GetMapping("/v1/admin/redemptions")
    @Operation(summary = "查询核销审计",operationId = "listAdminRedemptions")
    public Result<PageResult<VoucherRedemptionVO>> list(@RequestParam(defaultValue = "1") @Min(1) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        log.info("[管理核销查询] 查询列表，page={}，size={}",page,size);
        return Result.ok(lists.admin(page,size));
    }
    /** 返回指定核销完整历史与最新退款/结算展示状态。 */
    @GetMapping("/v1/admin/redemptions/{id}")
    @Operation(summary = "核销审计详情",operationId = "getAdminRedemption")
    public Result<VoucherRedemptionVO> get(@Parameter(description = "核销ID",required = true) @PathVariable String id) {
        Long parsed=IdUtils.parse(id,"redemptionId"); log.info("[管理核销查询] 查询详情，redemptionId={}",parsed);
        return Result.ok(details.admin(parsed));
    }
}
