package com.roamly.finance.controller;

import com.roamly.finance.exception.FinanceBusinessException;
import com.roamly.finance.result.FinanceErrorResult;
import com.roamly.finance.service.FinanceSettlementService;

import com.roamly.finance.result.PageResult;
import com.roamly.finance.result.Result;
import com.roamly.finance.vo.SettlementBatchVO;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Pattern;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 管理端结算查询与失败重试，以及商户端结算查询入口。 */
@Validated
@RestController
@SecurityRequirement(name = "BearerAuth")
@Tag(name = "结算与导出")
public class SettlementController {
    private final FinanceSettlementService service;

    public SettlementController(FinanceSettlementService service) { this.service = service; }

    @GetMapping("/v1/admin/settlements")
    @Operation(summary = "查询结算批次", operationId = "listAdminSettlements")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "分页查询成功", useReturnTypeSchema = true),
        @ApiResponse(responseCode = "400", description = "分页参数无效",
                content = @Content(schema = @Schema(implementation = FinanceErrorResult.class))),
        @ApiResponse(responseCode = "401", description = "管理员登录无效或已过期",
                content = @Content(schema = @Schema(implementation = FinanceErrorResult.class))),
        @ApiResponse(responseCode = "403", description = "管理员无结算管理权限",
                content = @Content(schema = @Schema(implementation = FinanceErrorResult.class))),
        @ApiResponse(responseCode = "503", description = "管理员认证服务不可用",
                content = @Content(schema = @Schema(implementation = FinanceErrorResult.class)))
    })
    public Result<PageResult<SettlementBatchVO>> listAdmin(
            @RequestParam(defaultValue = "1") @Min(1) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        validatePage(page, size);
        return Result.ok(service.listAdmin(page, size));
    }

    @GetMapping("/v1/admin/settlements/{id}")
    @Operation(summary = "结算详情", operationId = "getAdminSettlement")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "查询成功", useReturnTypeSchema = true),
        @ApiResponse(responseCode = "400", description = "结算批次ID无效",
                content = @Content(schema = @Schema(implementation = FinanceErrorResult.class))),
        @ApiResponse(responseCode = "401", description = "管理员登录无效或已过期",
                content = @Content(schema = @Schema(implementation = FinanceErrorResult.class))),
        @ApiResponse(responseCode = "403", description = "管理员无结算管理权限",
                content = @Content(schema = @Schema(implementation = FinanceErrorResult.class))),
        @ApiResponse(responseCode = "404", description = "结算批次不存在",
                content = @Content(schema = @Schema(implementation = FinanceErrorResult.class))),
        @ApiResponse(responseCode = "503", description = "管理员认证服务不可用",
                content = @Content(schema = @Schema(implementation = FinanceErrorResult.class)))
    })
    public Result<SettlementBatchVO> getAdmin(@PathVariable String id) {
        return Result.ok(service.getAdmin(parseId(id)));
    }

    @PostMapping("/v1/admin/settlements/{id}/retry")
    @Operation(summary = "重试结算", operationId = "retryAdminSettlement")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "重试完成或幂等重放",
                useReturnTypeSchema = true),
        @ApiResponse(responseCode = "400", description = "ID或幂等键无效",
                content = @Content(schema = @Schema(implementation = FinanceErrorResult.class))),
        @ApiResponse(responseCode = "401", description = "管理员登录无效或已过期",
                content = @Content(schema = @Schema(implementation = FinanceErrorResult.class))),
        @ApiResponse(responseCode = "403", description = "管理员无结算管理权限",
                content = @Content(schema = @Schema(implementation = FinanceErrorResult.class))),
        @ApiResponse(responseCode = "404", description = "结算批次不存在",
                content = @Content(schema = @Schema(implementation = FinanceErrorResult.class))),
        @ApiResponse(responseCode = "409", description = "已成功、处理中或幂等键冲突",
                content = @Content(schema = @Schema(implementation = FinanceErrorResult.class))),
        @ApiResponse(responseCode = "503", description = "管理员认证服务不可用",
                content = @Content(schema = @Schema(implementation = FinanceErrorResult.class)))
    })
    public Result<SettlementBatchVO> retry(
            @PathVariable String id,
            @RequestHeader("Idempotency-Key")
            @Pattern(regexp = "[A-Za-z0-9._:-]{8,128}") String idempotencyKey) {
        if (idempotencyKey == null
                || !idempotencyKey.matches("[A-Za-z0-9._:-]{8,128}")) {
            throw FinanceBusinessException.badRequest(
                    "VALIDATION_FAILED", "请求参数校验失败");
        }
        return Result.ok(service.retryAdmin(parseId(id), idempotencyKey));
    }

    @GetMapping("/v1/merchant/settlements")
    @Operation(summary = "查询商户结算", operationId = "listMerchantSettlements")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "分页查询成功", useReturnTypeSchema = true),
        @ApiResponse(responseCode = "400", description = "分页参数无效",
                content = @Content(schema = @Schema(implementation = FinanceErrorResult.class))),
        @ApiResponse(responseCode = "401", description = "商户登录无效或已过期",
                content = @Content(schema = @Schema(implementation = FinanceErrorResult.class))),
        @ApiResponse(responseCode = "403", description = "商户账号尚未激活",
                content = @Content(schema = @Schema(implementation = FinanceErrorResult.class))),
        @ApiResponse(responseCode = "503", description = "商户认证服务不可用",
                content = @Content(schema = @Schema(implementation = FinanceErrorResult.class)))
    })
    public Result<PageResult<SettlementBatchVO>> listMerchant(
            @RequestParam(defaultValue = "1") @Min(1) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        validatePage(page, size);
        return Result.ok(service.listMerchant(page, size));
    }

    @GetMapping("/v1/merchant/settlements/{id}")
    @Operation(summary = "商户结算详情", operationId = "getMerchantSettlement")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "查询成功", useReturnTypeSchema = true),
        @ApiResponse(responseCode = "400", description = "结算批次ID无效",
                content = @Content(schema = @Schema(implementation = FinanceErrorResult.class))),
        @ApiResponse(responseCode = "401", description = "商户登录无效或已过期",
                content = @Content(schema = @Schema(implementation = FinanceErrorResult.class))),
        @ApiResponse(responseCode = "403", description = "商户账号尚未激活",
                content = @Content(schema = @Schema(implementation = FinanceErrorResult.class))),
        @ApiResponse(responseCode = "404", description = "结算批次不存在或不属于当前门店",
                content = @Content(schema = @Schema(implementation = FinanceErrorResult.class))),
        @ApiResponse(responseCode = "503", description = "商户认证服务不可用",
                content = @Content(schema = @Schema(implementation = FinanceErrorResult.class)))
    })
    public Result<SettlementBatchVO> getMerchant(@PathVariable String id) {
        return Result.ok(service.getMerchant(parseId(id)));
    }

    private long parseId(String value) {
        try {
            long id = Long.parseLong(value);
            if (id < 1) throw new NumberFormatException();
            return id;
        } catch (NumberFormatException exception) {
            throw FinanceBusinessException.badRequest(
                    "INVALID_ID", "settlementId必须是正整数字符串");
        }
    }

    private void validatePage(int page, int size) {
        if (page < 1 || size < 1 || size > 100) {
            throw FinanceBusinessException.badRequest(
                    "VALIDATION_FAILED", "请求参数校验失败");
        }
    }
}
