package com.roamly.finance.controller;

import com.roamly.finance.exception.FinanceBusinessException;
import com.roamly.finance.result.FinanceErrorResult;
import com.roamly.finance.service.FinanceRefundService;

import com.roamly.finance.dto.ConsumerRefundDTO;
import com.roamly.finance.dto.VoucherRefundDTO;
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
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Pattern;
import java.util.List;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 消费者退款申请和只读查询入口，路径与响应保持单体兼容。 */
@Validated
@RestController
@SecurityRequirement(name = "BearerAuth")
@Tag(name = "消费者退款")
public class VoucherRefundController {
    private final FinanceRefundService service;
    public VoucherRefundController(FinanceRefundService service) { this.service = service; }

    @PostMapping("/v1/users/me/vouchers/{voucherId}/refunds")
    @Operation(summary = "申请单券退款", operationId = "requestVoucherRefund")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "申请成功或幂等重放", useReturnTypeSchema = true),
        @ApiResponse(responseCode = "400", description = "券ID、数量、原因或幂等键无效",
                content = @Content(schema = @Schema(implementation = FinanceErrorResult.class))),
        @ApiResponse(responseCode = "401", description = "消费者登录无效或已过期",
                content = @Content(schema = @Schema(implementation = FinanceErrorResult.class))),
        @ApiResponse(responseCode = "404", description = "用户券不存在",
                content = @Content(schema = @Schema(implementation = FinanceErrorResult.class))),
        @ApiResponse(responseCode = "409", description = "退款资格、券状态或幂等冲突",
                content = @Content(schema = @Schema(implementation = FinanceErrorResult.class))),
        @ApiResponse(responseCode = "503", description = "身份、交易或事务服务不可用",
                content = @Content(schema = @Schema(implementation = FinanceErrorResult.class)))
    })
    public Result<VoucherRefundVO> request(
            @Parameter(description = "用户券ID")
            @PathVariable @Pattern(regexp = "[1-9]\\d{0,18}") String voucherId,
            @Valid @RequestBody VoucherRefundDTO request,
            @RequestHeader("Idempotency-Key")
            @Pattern(regexp = "[A-Za-z0-9._:-]{8,128}") String idempotencyKey) {
        return Result.ok(service.requestSingle(parseId(voucherId, "voucherId"), request,
                idempotencyKey));
    }

    @GetMapping("/v1/users/me/refunds")
    @Operation(summary = "查询我的退款", operationId = "listMyVoucherRefunds")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "分页查询成功", useReturnTypeSchema = true),
        @ApiResponse(responseCode = "400", description = "状态或分页参数无效",
                content = @Content(schema = @Schema(implementation = FinanceErrorResult.class))),
        @ApiResponse(responseCode = "401", description = "消费者登录无效或已过期",
                content = @Content(schema = @Schema(implementation = FinanceErrorResult.class))),
        @ApiResponse(responseCode = "503", description = "消费者身份服务不可用",
                content = @Content(schema = @Schema(implementation = FinanceErrorResult.class)))
    })
    public Result<PageResult<VoucherRefundVO>> list(
            @Parameter(description = "退款状态；不传表示全部",
                    schema = @Schema(allowableValues = {
                        "REQUESTED", "PROCESSING", "SUCCEEDED", "FAILED", "REJECTED"}))
            @RequestParam(required = false) String status,
            @RequestParam(defaultValue = "1") @Min(1) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        return Result.ok(service.list(status, page, size));
    }

    @GetMapping("/v1/users/me/refunds/{id}")
    @Operation(summary = "查询退款详情", operationId = "getMyVoucherRefund")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "查询成功", useReturnTypeSchema = true),
        @ApiResponse(responseCode = "400", description = "退款ID无效",
                content = @Content(schema = @Schema(implementation = FinanceErrorResult.class))),
        @ApiResponse(responseCode = "401", description = "消费者登录无效或已过期",
                content = @Content(schema = @Schema(implementation = FinanceErrorResult.class))),
        @ApiResponse(responseCode = "404", description = "退款不存在或不属于当前消费者",
                content = @Content(schema = @Schema(implementation = FinanceErrorResult.class))),
        @ApiResponse(responseCode = "503", description = "消费者身份服务不可用",
                content = @Content(schema = @Schema(implementation = FinanceErrorResult.class)))
    })
    public Result<VoucherRefundVO> get(@PathVariable String id) {
        return Result.ok(service.get(parseId(id, "refundId")));
    }

    @GetMapping("/v1/users/me/refunds/{id}/timeline")
    @Operation(summary = "查询退款时间线", operationId = "getMyVoucherRefundTimeline")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "查询成功", useReturnTypeSchema = true),
        @ApiResponse(responseCode = "400", description = "退款ID无效",
                content = @Content(schema = @Schema(implementation = FinanceErrorResult.class))),
        @ApiResponse(responseCode = "401", description = "消费者登录无效或已过期",
                content = @Content(schema = @Schema(implementation = FinanceErrorResult.class))),
        @ApiResponse(responseCode = "404", description = "退款不存在或不属于当前消费者",
                content = @Content(schema = @Schema(implementation = FinanceErrorResult.class))),
        @ApiResponse(responseCode = "503", description = "消费者身份服务不可用",
                content = @Content(schema = @Schema(implementation = FinanceErrorResult.class)))
    })
    public Result<List<RefundTimelineEventVO>> timeline(@PathVariable String id) {
        return Result.ok(service.timeline(parseId(id, "refundId")));
    }

    @PostMapping("/v1/users/me/refunds")
    @Operation(summary = "按订单申请退款", operationId = "requestOrderRefund")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "申请成功或幂等重放", useReturnTypeSchema = true),
        @ApiResponse(responseCode = "400", description = "订单、券集合、原因或幂等键无效",
                content = @Content(schema = @Schema(implementation = FinanceErrorResult.class))),
        @ApiResponse(responseCode = "401", description = "消费者登录无效或已过期",
                content = @Content(schema = @Schema(implementation = FinanceErrorResult.class))),
        @ApiResponse(responseCode = "404", description = "订单不存在",
                content = @Content(schema = @Schema(implementation = FinanceErrorResult.class))),
        @ApiResponse(responseCode = "409", description = "退款资格、券状态或幂等冲突",
                content = @Content(schema = @Schema(implementation = FinanceErrorResult.class))),
        @ApiResponse(responseCode = "503", description = "身份、交易或事务服务不可用",
                content = @Content(schema = @Schema(implementation = FinanceErrorResult.class)))
    })
    public Result<VoucherRefundVO> requestOrder(@Valid @RequestBody ConsumerRefundDTO request,
            @RequestHeader("Idempotency-Key")
            @Pattern(regexp = "[A-Za-z0-9._:-]{8,128}") String idempotencyKey) {
        return Result.ok(service.requestOrder(request, idempotencyKey));
    }

    private long parseId(String value, String field) {
        try {
            long parsed = Long.parseLong(value);
            if (parsed < 1) throw new NumberFormatException();
            return parsed;
        } catch (NumberFormatException exception) {
            throw FinanceBusinessException.badRequest("INVALID_ID",
                    field + "必须是正整数字符串");
        }
    }
}
