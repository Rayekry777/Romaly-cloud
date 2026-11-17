package com.roamly.finance.controller;

import com.roamly.finance.result.FinanceErrorResult;
import com.roamly.finance.service.AdminFinanceService;

import com.roamly.finance.dto.CommissionRuleUpdateDTO;
import com.roamly.finance.result.PageResult;
import com.roamly.finance.result.Result;
import com.roamly.finance.vo.CommissionRuleVO;
import com.roamly.finance.vo.FundLedgerEntryVO;
import com.roamly.finance.vo.MerchantFinanceSummaryVO;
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
import jakarta.validation.constraints.Pattern;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 管理端服务费规则、资金账本和平台资金总览入口。 */
@Validated
@RestController
@SecurityRequirement(name = "BearerAuth")
@Tag(name = "佣金与资金账本")
public class AdminFinanceController {
    private final AdminFinanceService service;

    public AdminFinanceController(AdminFinanceService service) { this.service = service; }

    @GetMapping("/v1/admin/commission-rules")
    @Operation(summary = "查询佣金规则", operationId = "getCommissionRule")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "查询成功", useReturnTypeSchema = true),
        @ApiResponse(responseCode = "400", description = "门店ID无效",
                content = @Content(schema = @Schema(implementation = FinanceErrorResult.class))),
        @ApiResponse(responseCode = "401", description = "管理员登录无效或已过期",
                content = @Content(schema = @Schema(implementation = FinanceErrorResult.class))),
        @ApiResponse(responseCode = "403", description = "管理员无服务费管理权限",
                content = @Content(schema = @Schema(implementation = FinanceErrorResult.class))),
        @ApiResponse(responseCode = "503", description = "管理员身份服务不可用",
                content = @Content(schema = @Schema(implementation = FinanceErrorResult.class)))
    })
    public Result<CommissionRuleVO> rule(@RequestParam(required = false) String shopId) {
        return Result.ok(service.rule(shopId));
    }

    @PutMapping("/v1/admin/commission-rules")
    @Operation(summary = "更新佣金规则", operationId = "updateCommissionRule")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "更新或幂等重放成功",
                useReturnTypeSchema = true),
        @ApiResponse(responseCode = "400", description = "门店ID、请求体或幂等键无效",
                content = @Content(schema = @Schema(implementation = FinanceErrorResult.class))),
        @ApiResponse(responseCode = "401", description = "管理员登录无效或已过期",
                content = @Content(schema = @Schema(implementation = FinanceErrorResult.class))),
        @ApiResponse(responseCode = "403", description = "管理员无服务费管理权限",
                content = @Content(schema = @Schema(implementation = FinanceErrorResult.class))),
        @ApiResponse(responseCode = "409", description = "版本冲突或幂等键用于不同请求",
                content = @Content(schema = @Schema(implementation = FinanceErrorResult.class))),
        @ApiResponse(responseCode = "503", description = "管理员身份服务不可用",
                content = @Content(schema = @Schema(implementation = FinanceErrorResult.class)))
    })
    public Result<CommissionRuleVO> update(@RequestParam(required = false) String shopId,
            @Valid @RequestBody CommissionRuleUpdateDTO request,
            @RequestHeader("Idempotency-Key")
            @Pattern(regexp = "[A-Za-z0-9._:-]{8,128}") String idempotencyKey) {
        return Result.ok(service.update(shopId, request, idempotencyKey));
    }

    @GetMapping("/v1/admin/ledger-entries")
    @Operation(summary = "查询资金账本", operationId = "listLedgerEntries")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "分页查询成功", useReturnTypeSchema = true),
        @ApiResponse(responseCode = "400", description = "分页参数无效",
                content = @Content(schema = @Schema(implementation = FinanceErrorResult.class))),
        @ApiResponse(responseCode = "401", description = "管理员登录无效或已过期",
                content = @Content(schema = @Schema(implementation = FinanceErrorResult.class))),
        @ApiResponse(responseCode = "403", description = "管理员无服务费管理权限",
                content = @Content(schema = @Schema(implementation = FinanceErrorResult.class))),
        @ApiResponse(responseCode = "503", description = "管理员身份服务不可用",
                content = @Content(schema = @Schema(implementation = FinanceErrorResult.class)))
    })
    public Result<PageResult<FundLedgerEntryVO>> ledger(
            @RequestParam(defaultValue = "1") @Min(1) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        return Result.ok(service.ledger(page, size));
    }

    @GetMapping("/v1/admin/finance/summary")
    @Operation(summary = "查询平台资金总览", operationId = "getAdminFinanceSummary")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "查询成功", useReturnTypeSchema = true),
        @ApiResponse(responseCode = "401", description = "管理员登录无效或已过期",
                content = @Content(schema = @Schema(implementation = FinanceErrorResult.class))),
        @ApiResponse(responseCode = "403", description = "管理员无服务费管理权限",
                content = @Content(schema = @Schema(implementation = FinanceErrorResult.class))),
        @ApiResponse(responseCode = "503", description = "管理员身份服务不可用",
                content = @Content(schema = @Schema(implementation = FinanceErrorResult.class)))
    })
    public Result<MerchantFinanceSummaryVO> summary() {
        return Result.ok(service.summary());
    }
}
