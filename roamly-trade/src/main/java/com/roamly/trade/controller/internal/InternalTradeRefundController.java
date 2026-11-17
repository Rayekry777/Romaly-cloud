package com.roamly.trade.controller.internal;

import com.roamly.trade.result.TradeErrorResult;
import com.roamly.trade.service.TradeRefundDecisionService;
import com.roamly.trade.service.TradeRefundExecutionResultService;
import com.roamly.trade.service.TradeRefundReservationService;

import com.roamly.api.trade.RefundReservationCommand;
import com.roamly.api.trade.RefundReservationReceipt;
import com.roamly.api.trade.RefundDecisionCommand;
import com.roamly.api.trade.RefundDecisionReceipt;
import com.roamly.api.trade.RefundExecutionResultCommand;
import com.roamly.api.trade.RefundExecutionResultReceipt;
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

/** 仅向受信finance暴露退款券预占，不返回trade实体或完整券码。 */
@Validated
@RestController
@RequestMapping("/internal/v1/refunds")
@SecurityRequirement(name = "ServiceIdentity")
@Tag(name = "内部退款交易命令")
public class InternalTradeRefundController {
    private final TradeRefundReservationService service;
    private final TradeRefundDecisionService decisions;
    private final TradeRefundExecutionResultService results;
    private final HttpServletRequest servletRequest;

    public InternalTradeRefundController(TradeRefundReservationService service,
            TradeRefundDecisionService decisions,
            TradeRefundExecutionResultService results,
            HttpServletRequest servletRequest) {
        this.service = service; this.decisions = decisions; this.results = results;
        this.servletRequest = servletRequest;
    }

    @PostMapping("/reservations")
    @Operation(summary = "预占消费者退款券", operationId = "reserveConsumerRefundVouchers")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "预占成功或幂等重放", useReturnTypeSchema = true),
        @ApiResponse(responseCode = "400", description = "ID、券集合或幂等键无效",
                content = @Content(schema = @Schema(implementation = TradeErrorResult.class))),
        @ApiResponse(responseCode = "401", description = "服务身份无效或请求重放",
                content = @Content(schema = @Schema(implementation = TradeErrorResult.class))),
        @ApiResponse(responseCode = "403", description = "调用方、范围或事务上下文不允许",
                content = @Content(schema = @Schema(implementation = TradeErrorResult.class))),
        @ApiResponse(responseCode = "404", description = "订单不存在或不属于消费者",
                content = @Content(schema = @Schema(implementation = TradeErrorResult.class))),
        @ApiResponse(responseCode = "409", description = "订单、券、规则或幂等状态冲突",
                content = @Content(schema = @Schema(implementation = TradeErrorResult.class))),
        @ApiResponse(responseCode = "503", description = "服务身份防重放存储不可用",
                content = @Content(schema = @Schema(implementation = TradeErrorResult.class)))
    })
    public RefundReservationReceipt reserve(
            @RequestHeader("Idempotency-Key")
            @Pattern(regexp = "[A-Za-z0-9._:-]{8,128}") String idempotencyKey,
            @Valid @RequestBody RefundReservationCommand command) {
        return service.reserve((String) servletRequest.getAttribute("roamly.service.caller"),
                idempotencyKey, command);
    }

    @PostMapping("/decisions")
    @Operation(summary = "同步退款人工审核结果", operationId = "applyRefundDecision")
    public RefundDecisionReceipt decide(
            @RequestHeader("Idempotency-Key")
            @Pattern(regexp = "[A-Za-z0-9._:-]{8,128}") String idempotencyKey,
            @Valid @RequestBody RefundDecisionCommand command) {
        return decisions.decide((String) servletRequest.getAttribute("roamly.service.caller"),
                idempotencyKey, command);
    }

    @PostMapping("/results")
    @Operation(summary = "同步退款渠道执行结果", operationId = "applyRefundExecutionResult")
    public RefundExecutionResultReceipt applyResult(
            @RequestHeader("Idempotency-Key")
            @Pattern(regexp = "[A-Za-z0-9._:-]{8,128}") String idempotencyKey,
            @Valid @RequestBody RefundExecutionResultCommand command) {
        return results.apply((String) servletRequest.getAttribute("roamly.service.caller"),
                idempotencyKey, command);
    }
}
