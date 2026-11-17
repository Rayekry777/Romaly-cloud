package com.roamly.trade.controller;

import com.roamly.trade.service.MerchantRedemptionIncomeService;

import com.roamly.trade.result.ErrorResult;
import com.roamly.trade.result.Result;
import com.roamly.trade.utils.converter.IdUtils;
import com.roamly.trade.vo.RedemptionIncomeBreakdownVO;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.*;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.*;

/** 商户门店核销收入查询，核销员可读取，不推导当前退款或可撤销标志。 */
@RestController @Slf4j
@Tag(name = "商户核销") @SecurityRequirement(name = "BearerAuth")
public class MerchantRedemptionIncomeController {
    private final MerchantRedemptionIncomeService service;
    public MerchantRedemptionIncomeController(MerchantRedemptionIncomeService service) { this.service = service; }

    /** 返回核销时八项冻结金额与费率，撤销记录同样返回原快照。 */
    @GetMapping("/v1/merchant/redemptions/{id}/income-breakdown")
    @Operation(summary = "查询核销收入明细",operationId = "getMerchantRedemptionIncomeBreakdown")
    @ApiResponses({
        @ApiResponse(responseCode = "200",description = "核销收入快照",useReturnTypeSchema = true),
        @ApiResponse(responseCode = "400",description = "核销ID无效",content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "401",description = "商户会话失效",content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "403",description = "账号、激活或门店状态拒绝",content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "404",description = "核销记录不存在或不属于本店",content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "409",description = "商户绑定门店缺失",content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "503",description = "商户权威服务不可用",content = @Content(schema = @Schema(implementation = ErrorResult.class)))})
    public Result<RedemptionIncomeBreakdownVO> get(@Parameter(description = "核销ID",required = true) @PathVariable String id) {
        Long redemptionId = IdUtils.parse(id,"redemptionId");
        log.info("[核销收入查询] 查询历史快照，redemptionId={}",redemptionId);
        return Result.ok(service.get(redemptionId));
    }
}
