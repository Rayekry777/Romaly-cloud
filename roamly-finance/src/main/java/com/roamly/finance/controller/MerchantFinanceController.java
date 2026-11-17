package com.roamly.finance.controller;

import com.roamly.finance.result.FinanceErrorResult;
import com.roamly.finance.service.MerchantFinanceService;

import com.roamly.finance.result.Result;
import com.roamly.finance.vo.MerchantFinanceSummaryVO;
import com.roamly.finance.vo.MerchantTodayFinanceVO;
import com.roamly.finance.vo.ServiceFeePolicyVO;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.format.annotation.DateTimeFormat;
import java.time.LocalDate;

/** 商户端累计资金与当前服务费只读入口。 */
@RestController
@SecurityRequirement(name = "BearerAuth")
@Tag(name = "佣金与资金账本")
public class MerchantFinanceController {
    private final MerchantFinanceService service;

    public MerchantFinanceController(MerchantFinanceService service) {
        this.service = service;
    }

    /** 查询当前权威门店的累计资金摘要。 */
    @GetMapping("/v1/merchant/finance/summary")
    @Operation(summary = "查询商户财务摘要", operationId = "getMerchantFinanceSummary")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "查询成功", useReturnTypeSchema = true),
        @ApiResponse(responseCode = "401", description = "商户登录无效或已过期",
                content = @Content(schema = @Schema(implementation = FinanceErrorResult.class))),
        @ApiResponse(responseCode = "403", description = "商户账号尚未激活",
                content = @Content(schema = @Schema(implementation = FinanceErrorResult.class))),
        @ApiResponse(responseCode = "503", description = "商户认证服务不可用",
                content = @Content(schema = @Schema(implementation = FinanceErrorResult.class)))
    })
    public Result<MerchantFinanceSummaryVO> summary() {
        return Result.ok(service.summary());
    }

    /** 查询当前门店指定北京时间自然日的团购收银数据。 */
    @GetMapping("/v1/merchant/finance/today")
    @Operation(summary = "查询商户今日团购收银", operationId = "getMerchantTodayFinance")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "查询成功", useReturnTypeSchema = true),
        @ApiResponse(responseCode = "400", description = "日期格式无效",
                content = @Content(schema = @Schema(implementation = FinanceErrorResult.class))),
        @ApiResponse(responseCode = "401", description = "商户登录无效或已过期",
                content = @Content(schema = @Schema(implementation = FinanceErrorResult.class))),
        @ApiResponse(responseCode = "403", description = "商户账号尚未激活",
                content = @Content(schema = @Schema(implementation = FinanceErrorResult.class))),
        @ApiResponse(responseCode = "503", description = "商户认证或交易汇总服务不可用",
                content = @Content(schema = @Schema(implementation = FinanceErrorResult.class)))
    })
    public Result<MerchantTodayFinanceVO> today(
            @RequestParam(required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date) {
        return Result.ok(service.today(date));
    }

    /** 查询当前门店覆盖或平台默认的软件服务费规则。 */
    @GetMapping("/v1/merchant/finance/service-fee-policy")
    @Operation(summary = "查询当前门店软件服务费规则",
            operationId = "getMerchantServiceFeePolicy")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "查询成功", useReturnTypeSchema = true),
        @ApiResponse(responseCode = "401", description = "商户登录无效或已过期",
                content = @Content(schema = @Schema(implementation = FinanceErrorResult.class))),
        @ApiResponse(responseCode = "403", description = "商户账号尚未激活",
                content = @Content(schema = @Schema(implementation = FinanceErrorResult.class))),
        @ApiResponse(responseCode = "503", description = "商户认证服务不可用",
                content = @Content(schema = @Schema(implementation = FinanceErrorResult.class)))
    })
    public Result<ServiceFeePolicyVO> serviceFeePolicy() {
        return Result.ok(service.serviceFeePolicy());
    }

}
