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
import java.time.LocalDateTime;
import lombok.extern.slf4j.Slf4j;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.*;

/** 商户核销列表与详情，前置经营门禁与门店隔离始终由服务自行执行。 */
@RestController @Slf4j @Tag(name = "商户核销") @SecurityRequirement(name = "BearerAuth")
@ApiResponses({
    @ApiResponse(responseCode = "200",description = "核销查询结果",useReturnTypeSchema = true),
    @ApiResponse(responseCode = "400",description = "ID、状态、关键词、时间或分页无效",content = @Content(schema = @Schema(implementation = ErrorResult.class))),
    @ApiResponse(responseCode = "401",description = "商户会话失效",content = @Content(schema = @Schema(implementation = ErrorResult.class))),
    @ApiResponse(responseCode = "403",description = "商户经营状态拒绝",content = @Content(schema = @Schema(implementation = ErrorResult.class))),
    @ApiResponse(responseCode = "404",description = "核销不存在或不属于本店",content = @Content(schema = @Schema(implementation = ErrorResult.class))),
    @ApiResponse(responseCode = "409",description = "商户绑定门店缺失",content = @Content(schema = @Schema(implementation = ErrorResult.class))),
    @ApiResponse(responseCode = "503",description = "身份或资金权威服务不可用",content = @Content(schema = @Schema(implementation = ErrorResult.class)))})
public class MerchantRedemptionQueryController {
    private final RedemptionDetailQueryService details;
    private final RedemptionListQueryService lists;
    public MerchantRedemptionQueryController(RedemptionDetailQueryService details,RedemptionListQueryService lists) { this.details=details; this.lists=lists; }

    /** 按状态、关键词和闭开核销时间区间筛选后分页。 */
    @GetMapping("/v1/merchant/redemptions")
    @Operation(summary = "按状态、关键词和日期查询门店核销",operationId = "listMerchantRedemptions")
    public Result<PageResult<VoucherRedemptionVO>> list(
            @Parameter(description = "ALL、REDEEMED、REVERSIBLE、REVERSED、REFUNDED") @RequestParam(required = false) String status,
            @RequestParam(required = false) @Size(max = 120) String keyword,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime to,
            @RequestParam(defaultValue = "1") @Min(1) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        log.info("[商户核销查询] 查询列表，page={}，size={}",page,size);
        return Result.ok(lists.merchant(status,keyword,from,to,page,size));
    }

    /** 返回本店核销历史与当前资金展示状态。 */
    @GetMapping("/v1/merchant/redemptions/{id}")
    @Operation(summary = "查询门店核销详情",operationId = "getMerchantRedemption")
    public Result<VoucherRedemptionVO> get(@Parameter(description = "核销ID",required = true) @PathVariable String id) {
        Long parsed=IdUtils.parse(id,"redemptionId"); log.info("[商户核销查询] 查询详情，redemptionId={}",parsed);
        return Result.ok(details.merchant(parsed));
    }
}
