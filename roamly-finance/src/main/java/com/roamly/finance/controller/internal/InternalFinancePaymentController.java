package com.roamly.finance.controller.internal;

import com.roamly.finance.service.FinancePaymentCommandService;

import com.roamly.api.finance.PaymentCaptureCommand;
import com.roamly.api.finance.PaymentCaptureReceipt;
import com.roamly.api.finance.PaymentResolutionReceipt;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 只向受信trade服务开放支付事实写入。 */
@Validated
@RestController
@RequestMapping("/internal/v1/payments")
@SecurityRequirement(name = "ServiceIdentity")
@Tag(name = "内部支付事实")
public class InternalFinancePaymentController {
    private final FinancePaymentCommandService service;

    /** 注入唯一的支付事实命令实现。 */
    public InternalFinancePaymentController(FinancePaymentCommandService service) {
        this.service = service;
    }

    /** 接受已认证trade提交的支付事实和稳定业务幂等键。 */
    @PostMapping("/captures")
    @Operation(operationId = "capturePaymentFact", summary = "幂等保存支付事实与成功冻结账本")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "支付事实回执"),
        @ApiResponse(responseCode = "400", description = "请求或幂等键无效"),
        @ApiResponse(responseCode = "401", description = "服务身份无效或请求重放"),
        @ApiResponse(responseCode = "403", description = "调用范围不允许"),
        @ApiResponse(responseCode = "409", description = "幂等冲突或成功支付缺少全局事务"),
        @ApiResponse(responseCode = "503", description = "防重放存储不可用")
    })
    public PaymentCaptureReceipt capture(
            @RequestAttribute("roamly.service.caller") String caller,
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @Valid @RequestBody PaymentCaptureCommand command) {
        return service.capture(caller, idempotencyKey, command);
    }

    /** 在trade改变订单前只读解析首次支付事实，用于保持公开幂等重放语义。 */
    @GetMapping("/orders/{orderId}/resolutions/{idempotencyKey}")
    @Operation(operationId = "resolvePaymentFact", summary = "查询可复用的订单支付事实")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "支付事实查询结果"),
        @ApiResponse(responseCode = "400", description = "订单ID或幂等键无效"),
        @ApiResponse(responseCode = "401", description = "服务身份无效或请求重放"),
        @ApiResponse(responseCode = "403", description = "调用范围不允许"),
        @ApiResponse(responseCode = "503", description = "防重放存储不可用")
    })
    public PaymentResolutionReceipt resolve(
            @PathVariable String orderId,
            @PathVariable String idempotencyKey) {
        return service.resolve(orderId, idempotencyKey);
    }
}
