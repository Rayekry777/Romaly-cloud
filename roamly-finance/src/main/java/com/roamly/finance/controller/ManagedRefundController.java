package com.roamly.finance.controller;

import com.roamly.finance.exception.FinanceBusinessException;
import com.roamly.finance.result.FinanceErrorResult;
import com.roamly.finance.service.ManagedRefundService;

import com.roamly.finance.dto.AdminRefundDTO;
import com.roamly.finance.dto.MerchantRefundDTO;
import com.roamly.finance.result.Result;
import com.roamly.finance.vo.VoucherRefundVO;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Pattern;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/** 代申请与人工重试入口；处理顺序由账号门禁、MVC校验和业务授权共同保证。 */
@RestController
@SecurityRequirement(name = "BearerAuth")
@ApiResponses({
    @ApiResponse(responseCode = "200", description = "退款申请或重试成功", useReturnTypeSchema = true),
    @ApiResponse(responseCode = "400", description = "参数或幂等键无效", content = @Content(schema = @Schema(implementation = FinanceErrorResult.class))),
    @ApiResponse(responseCode = "401", description = "登录无效", content = @Content(schema = @Schema(implementation = FinanceErrorResult.class))),
    @ApiResponse(responseCode = "403", description = "账号、门店或角色无权操作", content = @Content(schema = @Schema(implementation = FinanceErrorResult.class))),
    @ApiResponse(responseCode = "404", description = "退款或本店订单不存在", content = @Content(schema = @Schema(implementation = FinanceErrorResult.class))),
    @ApiResponse(responseCode = "409", description = "退款资格、状态或幂等冲突", content = @Content(schema = @Schema(implementation = FinanceErrorResult.class))),
    @ApiResponse(responseCode = "503", description = "权威服务或全局事务暂不可用", content = @Content(schema = @Schema(implementation = FinanceErrorResult.class)))
})
public class ManagedRefundController {
    private final ManagedRefundService service;
    public ManagedRefundController(ManagedRefundService service) { this.service = service; }

    @PostMapping("/v1/merchant/after-sales")
    @Tag(name = "商户售后")
    @Operation(summary = "发起门店退款申请", operationId = "createMerchantAfterSale")
    public Result<VoucherRefundVO> merchant(@Valid @RequestBody MerchantRefundDTO request,
            @RequestHeader("Idempotency-Key") @Pattern(regexp = "[A-Za-z0-9._:-]{8,128}") String key) {
        return Result.ok(service.merchant(request, key));
    }

    @PostMapping("/v1/admin/refunds")
    @Tag(name = "管理端退款")
    @Operation(summary = "管理员发起退款", operationId = "createAdminRefund")
    public Result<VoucherRefundVO> admin(@Valid @RequestBody AdminRefundDTO request,
            @RequestHeader("Idempotency-Key") @Pattern(regexp = "[A-Za-z0-9._:-]{8,128}") String key) {
        return Result.ok(service.admin(request, key));
    }

    @PostMapping("/v1/admin/refunds/{id}/retry")
    @Tag(name = "管理端退款")
    @Operation(summary = "重试退款", operationId = "retryAdminRefund")
    public Result<VoucherRefundVO> retry(@PathVariable String id,
            @RequestHeader("Idempotency-Key") @Pattern(regexp = "[A-Za-z0-9._:-]{8,128}") String key) {
        try {
            long parsed = Long.parseLong(id);
            if (parsed > 0) return Result.ok(service.retry(parsed, key));
        } catch (NumberFormatException ignored) { }
        throw FinanceBusinessException.badRequest("INVALID_ID", "refundId必须是正整数字符串");
    }
}
