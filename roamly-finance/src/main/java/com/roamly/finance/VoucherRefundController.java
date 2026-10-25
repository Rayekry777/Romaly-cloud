package com.roamly.finance;

import com.ray.dto.ConsumerRefundDTO;
import com.ray.dto.VoucherRefundDTO;
import com.ray.result.Result;
import com.ray.vo.VoucherRefundVO;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Pattern;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/** 消费者退款申请公开入口，路径和响应保持单体兼容。 */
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
        return Result.ok(service.requestSingle(Long.parseLong(voucherId), request, idempotencyKey));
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
}
