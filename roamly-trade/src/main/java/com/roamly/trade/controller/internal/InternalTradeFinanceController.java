package com.roamly.trade.controller.internal;

import com.roamly.trade.service.TradeFinanceSummaryService;

import com.roamly.api.trade.MerchantDailyRedemptionSummary;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.Positive;
import java.time.LocalDate;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 仅向独立finance汇总身份暴露门店自然日核销事实。 */
@Validated
@RestController
@RequestMapping("/internal/v1/finance")
@SecurityRequirement(name = "ServiceIdentity")
@Tag(name = "内部资金核销查询")
public class InternalTradeFinanceController {
    private final TradeFinanceSummaryService service;

    public InternalTradeFinanceController(TradeFinanceSummaryService service) {
        this.service = service;
    }

    /** 查询一个门店在指定北京时间自然日的成功核销汇总。 */
    @GetMapping("/shops/{shopId}/days/{date}/redemptions")
    @Operation(summary = "查询门店自然日核销汇总",
            operationId = "getInternalMerchantDailyRedemptions")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "查询成功", useReturnTypeSchema = true),
        @ApiResponse(responseCode = "400", description = "门店ID或日期无效"),
        @ApiResponse(responseCode = "401", description = "服务身份无效或请求重放"),
        @ApiResponse(responseCode = "403", description = "调用范围不允许"),
        @ApiResponse(responseCode = "503", description = "服务身份防重放存储不可用")
    })
    public MerchantDailyRedemptionSummary daily(
            @PathVariable @Positive long shopId,
            @PathVariable @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date) {
        return service.daily(shopId, date);
    }
}
