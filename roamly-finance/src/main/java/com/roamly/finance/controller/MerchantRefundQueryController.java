package com.roamly.finance.controller;

import com.roamly.finance.exception.FinanceBusinessException;
import com.roamly.finance.result.FinanceErrorResult;
import com.roamly.finance.service.MerchantRefundQueryService;

import com.roamly.finance.enums.MerchantAfterSaleStage;
import com.roamly.finance.result.PageResult;
import com.roamly.finance.result.Result;
import com.roamly.finance.vo.MerchantRefundCandidateVO;
import com.roamly.finance.vo.RefundTimelineEventVO;
import com.roamly.finance.vo.VoucherRefundVO;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.List;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 商户售后只读入口，所有业务事实仍由各自所属服务提供。 */
@Validated
@RestController
@RequestMapping("/v1/merchant/after-sales")
@SecurityRequirement(name = "BearerAuth")
@Tag(name = "商户售后")
@ApiResponses({
    @ApiResponse(responseCode = "401", description = "商户会话无效", content = @Content(schema = @Schema(implementation = FinanceErrorResult.class))),
    @ApiResponse(responseCode = "403", description = "经营状态或售后权限拒绝", content = @Content(schema = @Schema(implementation = FinanceErrorResult.class))),
    @ApiResponse(responseCode = "503", description = "merchant、trade或product权威依赖不可用", content = @Content(schema = @Schema(implementation = FinanceErrorResult.class)))
})
public class MerchantRefundQueryController {
    private final MerchantRefundQueryService service;

    public MerchantRefundQueryController(MerchantRefundQueryService service) { this.service = service; }

    @GetMapping
    @Operation(summary = "查询门店售后", operationId = "MerchantRefundController_list")
    @ApiResponse(responseCode = "200", description = "查询成功", useReturnTypeSchema = true)
    public Result<PageResult<VoucherRefundVO>> list(
            @Parameter(description = "精确退款状态；不能与stage同时使用")
            @RequestParam(required = false) String status,
            @Parameter(description = "页面聚合阶段；不能与status同时使用")
            @RequestParam(required = false) MerchantAfterSaleStage stage,
            @Parameter(description = "退款单号、订单号或完整券码精确关键词")
            @RequestParam(required = false) @Size(max = 64) String keyword,
            @RequestParam(defaultValue = "1") @Min(1) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        if (status != null && !status.isBlank() && stage != null) {
            throw FinanceBusinessException.badRequest("INVALID_REFUND_FILTER", "status 与 stage 不能同时使用");
        }
        return Result.ok(service.list(status, stage, keyword, page, size));
    }

    @GetMapping("/candidate")
    @Operation(summary = "查询退款候选订单", operationId = "MerchantRefundController_candidate")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "查询成功", useReturnTypeSchema = true),
        @ApiResponse(responseCode = "404", description = "本店订单号或完整券码未命中", content = @Content(schema = @Schema(implementation = FinanceErrorResult.class)))
    })
    public Result<MerchantRefundCandidateVO> candidate(
            @Parameter(description = "本店订单号或完整券码", required = true)
            @RequestParam @NotBlank @Size(max = 64) String keyword) {
        return Result.ok(service.candidate(keyword));
    }

    @GetMapping("/{id}")
    @Operation(summary = "查询售后详情", operationId = "MerchantRefundController_get")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "查询成功", useReturnTypeSchema = true),
        @ApiResponse(responseCode = "404", description = "售后不存在或不属于当前门店", content = @Content(schema = @Schema(implementation = FinanceErrorResult.class)))
    })
    public Result<VoucherRefundVO> get(@PathVariable String id) {
        return Result.ok(service.get(parseId(id)));
    }

    @GetMapping("/{id}/timeline")
    @Operation(summary = "查询售后时间线", operationId = "MerchantRefundController_timeline")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "查询成功", useReturnTypeSchema = true),
        @ApiResponse(responseCode = "404", description = "售后不存在或不属于当前门店", content = @Content(schema = @Schema(implementation = FinanceErrorResult.class)))
    })
    public Result<List<RefundTimelineEventVO>> timeline(@PathVariable String id) {
        return Result.ok(service.timeline(parseId(id)));
    }

    private long parseId(String value) {
        try {
            long parsed = Long.parseLong(value);
            if (parsed < 1) throw new NumberFormatException();
            return parsed;
        } catch (NumberFormatException exception) {
            throw FinanceBusinessException.badRequest("INVALID_ID", "refundId必须是正整数字符串");
        }
    }
}
