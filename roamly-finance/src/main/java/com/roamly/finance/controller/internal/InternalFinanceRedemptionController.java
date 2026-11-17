package com.roamly.finance.controller.internal;

import com.roamly.finance.service.FinanceRedemptionCommandService;

import com.roamly.api.finance.RedemptionRecognitionCommand;
import com.roamly.api.finance.RedemptionRecognitionReceipt;
import com.roamly.api.finance.RedemptionReversalCommand;
import com.roamly.api.finance.RedemptionReversalReceipt;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 只向具备核销资金范围的trade服务开放账本确认命令。 */
@RestController
@RequestMapping("/internal/v1/redemptions")
@SecurityRequirement(name = "ServiceIdentity")
@Tag(name = "内部核销资金")
public class InternalFinanceRedemptionController {
    private final FinanceRedemptionCommandService service;

    public InternalFinanceRedemptionController(FinanceRedemptionCommandService service) {
        this.service = service;
    }

    /** 在调用方Seata事务中幂等确认一次核销收入与服务费。 */
    @PostMapping("/recognitions")
    @Operation(operationId = "recognizeRedemptionFinance", summary = "幂等确认核销收入与服务费")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "核销资金快照"),
        @ApiResponse(responseCode = "400", description = "请求或幂等键无效"),
        @ApiResponse(responseCode = "401", description = "服务身份无效或请求重放"),
        @ApiResponse(responseCode = "403", description = "调用范围不允许"),
        @ApiResponse(responseCode = "409", description = "幂等冲突或缺少全局事务"),
        @ApiResponse(responseCode = "503", description = "防重放存储不可用")
    })
    public RedemptionRecognitionReceipt recognize(
            @RequestAttribute("roamly.service.caller") String caller,
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @Valid @RequestBody RedemptionRecognitionCommand command) {
        return service.recognize(caller, idempotencyKey, command);
    }

    /** 在调用方Seata事务中校验未结算/未退款并追加原核销的反向分录。 */
    @PostMapping("/reversals")
    @Operation(operationId = "reverseRedemptionFinance", summary = "幂等冲回核销收入与服务费")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "核销反向资金快照"),
        @ApiResponse(responseCode = "400", description = "请求或幂等键无效"),
        @ApiResponse(responseCode = "401", description = "服务身份无效或请求重放"),
        @ApiResponse(responseCode = "403", description = "调用范围不允许"),
        @ApiResponse(responseCode = "409", description = "已结算、退款中、原账本缺失或幂等冲突"),
        @ApiResponse(responseCode = "503", description = "防重放存储不可用")
    })
    public RedemptionReversalReceipt reverse(
            @RequestAttribute("roamly.service.caller") String caller,
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @Valid @RequestBody RedemptionReversalCommand command) {
        return service.reverse(caller, idempotencyKey, command);
    }
}
