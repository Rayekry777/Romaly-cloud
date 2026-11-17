package com.roamly.finance.controller;

import com.roamly.finance.exception.FinanceBusinessException;
import com.roamly.finance.result.FinanceErrorResult;
import com.roamly.finance.service.FinanceRefundService;

import com.roamly.finance.result.PageResult;
import com.roamly.finance.result.Result;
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
import java.util.List;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.web.bind.annotation.RestController;

/** 管理端退款工作台入口；渠道重试和管理端代申请由后续切片提供。 */
@Validated
@RestController
@RequestMapping("/v1/admin/refunds")
@SecurityRequirement(name = "BearerAuth")
@Tag(name = "管理端退款")
public class AdminRefundController {
    private final FinanceRefundService service;

    public AdminRefundController(FinanceRefundService service) { this.service = service; }

    @GetMapping
    @Operation(summary = "查询退款列表", operationId = "listAdminRefunds")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "分页查询成功", useReturnTypeSchema = true),
        @ApiResponse(responseCode = "400", description = "状态、队列或分页参数无效",
                content = @Content(schema = @Schema(implementation = FinanceErrorResult.class))),
        @ApiResponse(responseCode = "401", description = "管理员登录无效或已过期",
                content = @Content(schema = @Schema(implementation = FinanceErrorResult.class))),
        @ApiResponse(responseCode = "403", description = "管理员无退款管理权限",
                content = @Content(schema = @Schema(implementation = FinanceErrorResult.class))),
        @ApiResponse(responseCode = "503", description = "管理员身份服务不可用",
                content = @Content(schema = @Schema(implementation = FinanceErrorResult.class)))
    })
    public Result<PageResult<VoucherRefundVO>> list(
            @Parameter(description = "退款状态") @RequestParam(required = false) String status,
            @Parameter(description = "退款工作队列") @RequestParam(required = false) String queue,
            @RequestParam(defaultValue = "1") @Min(1) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        return Result.ok(service.listAdmin(status, queue, page, size));
    }

    @GetMapping("/{id}")
    @Operation(summary = "查询退款详情", operationId = "getAdminRefund")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "查询成功", useReturnTypeSchema = true),
        @ApiResponse(responseCode = "400", description = "退款ID无效",
                content = @Content(schema = @Schema(implementation = FinanceErrorResult.class))),
        @ApiResponse(responseCode = "401", description = "管理员登录无效或已过期",
                content = @Content(schema = @Schema(implementation = FinanceErrorResult.class))),
        @ApiResponse(responseCode = "403", description = "管理员无退款管理权限",
                content = @Content(schema = @Schema(implementation = FinanceErrorResult.class))),
        @ApiResponse(responseCode = "404", description = "退款不存在",
                content = @Content(schema = @Schema(implementation = FinanceErrorResult.class))),
        @ApiResponse(responseCode = "503", description = "管理员身份服务不可用",
                content = @Content(schema = @Schema(implementation = FinanceErrorResult.class)))
    })
    public Result<VoucherRefundVO> get(@PathVariable String id) {
        return Result.ok(service.getAdmin(parseId(id)));
    }

    @GetMapping("/{id}/timeline")
    @Operation(summary = "查询退款时间线", operationId = "getAdminRefundTimeline")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "查询成功", useReturnTypeSchema = true),
        @ApiResponse(responseCode = "400", description = "退款ID无效",
                content = @Content(schema = @Schema(implementation = FinanceErrorResult.class))),
        @ApiResponse(responseCode = "401", description = "管理员登录无效或已过期",
                content = @Content(schema = @Schema(implementation = FinanceErrorResult.class))),
        @ApiResponse(responseCode = "403", description = "管理员无退款管理权限",
                content = @Content(schema = @Schema(implementation = FinanceErrorResult.class))),
        @ApiResponse(responseCode = "404", description = "退款不存在",
                content = @Content(schema = @Schema(implementation = FinanceErrorResult.class))),
        @ApiResponse(responseCode = "503", description = "管理员身份服务不可用",
                content = @Content(schema = @Schema(implementation = FinanceErrorResult.class)))
    })
    public Result<List<RefundTimelineEventVO>> timeline(@PathVariable String id) {
        return Result.ok(service.timelineAdmin(parseId(id)));
    }

    @PostMapping("/{id}/approval")
    @Operation(summary = "通过退款", operationId = "approveAdminRefund")
    public Result<VoucherRefundVO> approve(@PathVariable String id,
            @RequestHeader("Idempotency-Key")
            @Pattern(regexp = "[A-Za-z0-9._:-]{8,128}") String key) {
        return Result.ok(service.decideAdmin(parseId(id), true, null, key));
    }

    @PostMapping("/{id}/rejection")
    @Operation(summary = "驳回退款", operationId = "rejectAdminRefund")
    public Result<VoucherRefundVO> reject(@PathVariable String id,
            @RequestHeader("Idempotency-Key")
            @Pattern(regexp = "[A-Za-z0-9._:-]{8,128}") String key,
            @RequestParam @NotBlank @Size(max = 500) String reason) {
        return Result.ok(service.decideAdmin(parseId(id), false, reason, key));
    }

    private long parseId(String value) {
        try {
            long parsed = Long.parseLong(value);
            if (parsed < 1) throw new NumberFormatException();
            return parsed;
        } catch (NumberFormatException exception) {
            throw FinanceBusinessException.badRequest(
                    "INVALID_ID", "refundId必须是正整数字符串");
        }
    }
}
