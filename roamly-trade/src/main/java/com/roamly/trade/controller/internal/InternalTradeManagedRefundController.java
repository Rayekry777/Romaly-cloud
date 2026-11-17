package com.roamly.trade.controller.internal;

import com.roamly.trade.result.TradeErrorResult;
import com.roamly.trade.service.TradeManagedRefundReservationService;

import com.roamly.api.trade.ManagedRefundReservationCommand;
import com.roamly.api.trade.RefundReservationReceipt;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Pattern;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 仅向具有独立scope的finance暴露管理来源退款预占。 */
@Validated
@RestController
@RequestMapping("/internal/v1/refunds")
@SecurityRequirement(name = "ServiceIdentity")
@Tag(name = "内部管理退款交易命令")
public class InternalTradeManagedRefundController {
    private final TradeManagedRefundReservationService service;
    private final HttpServletRequest request;

    public InternalTradeManagedRefundController(TradeManagedRefundReservationService service,
            HttpServletRequest request) {
        this.service = service; this.request = request;
    }

    /** 预占商户或管理员来源的退款券并返回不可变交易快照。 */
    @PostMapping("/managed-reservations")
    @Operation(summary = "预占管理来源退款券", operationId = "reserveManagedRefundVouchers")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "预占成功或幂等重放", useReturnTypeSchema = true),
        @ApiResponse(responseCode = "400", description = "ID、来源、范围或幂等键无效",
                content = @Content(schema = @Schema(implementation = TradeErrorResult.class))),
        @ApiResponse(responseCode = "401", description = "服务身份无效或请求重放",
                content = @Content(schema = @Schema(implementation = TradeErrorResult.class))),
        @ApiResponse(responseCode = "403", description = "调用方、范围或事务上下文不允许",
                content = @Content(schema = @Schema(implementation = TradeErrorResult.class))),
        @ApiResponse(responseCode = "404", description = "商户订单不属于当前门店",
                content = @Content(schema = @Schema(implementation = TradeErrorResult.class))),
        @ApiResponse(responseCode = "409", description = "订单、券、规则或幂等状态冲突",
                content = @Content(schema = @Schema(implementation = TradeErrorResult.class))),
        @ApiResponse(responseCode = "503", description = "服务身份或商品权威服务不可用",
                content = @Content(schema = @Schema(implementation = TradeErrorResult.class)))
    })
    public RefundReservationReceipt reserve(
            @RequestHeader("Idempotency-Key")
            @Pattern(regexp = "[A-Za-z0-9._:-]{8,128}") String idempotencyKey,
            @Valid @RequestBody ManagedRefundReservationCommand command) {
        return service.reserve((String) request.getAttribute("roamly.service.caller"),
                idempotencyKey, command);
    }
}
