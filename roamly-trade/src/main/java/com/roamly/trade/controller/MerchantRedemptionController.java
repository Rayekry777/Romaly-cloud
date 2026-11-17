package com.roamly.trade.controller;

import com.roamly.trade.service.VoucherRedemptionConfirmationService;
import com.roamly.trade.service.VoucherRedemptionPreviewService;
import com.roamly.trade.service.VoucherRedemptionReversalService;

import com.roamly.trade.dto.VoucherRedemptionPreviewDTO;
import com.roamly.trade.dto.VoucherQrTokenPreviewDTO;
import com.roamly.trade.dto.VoucherRedemptionConfirmDTO;
import com.roamly.trade.dto.VoucherRedemptionReversalDTO;
import com.roamly.trade.exception.BusinessException;
import com.roamly.trade.result.ErrorResult;
import com.roamly.trade.result.Result;
import com.roamly.trade.vo.VoucherRedemptionPreviewVO;
import com.roamly.trade.vo.VoucherRedemptionVO;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 商户核销公开接口；预览无副作用，确认使用幂等键写入一次核销事实。 */
@Validated
@RestController
@RequestMapping("/v1/merchant/redemptions")
@SecurityRequirement(name = "BearerAuth")
@Tag(name = "商户核销")
public class MerchantRedemptionController {
    private final VoucherRedemptionPreviewService service;
    private final VoucherRedemptionConfirmationService confirmations;
    private final VoucherRedemptionReversalService reversals;

    public MerchantRedemptionController(VoucherRedemptionPreviewService service,
            VoucherRedemptionConfirmationService confirmations,
            VoucherRedemptionReversalService reversals) {
        this.service = service;
        this.confirmations = confirmations;
        this.reversals = reversals;
    }

    @PostMapping
    @Operation(summary = "确认核销", operationId = "confirmMerchantRedemption")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "核销成功或幂等重放", useReturnTypeSchema = true),
        @ApiResponse(responseCode = "400", description = "参数或预览令牌格式错误",
                content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "401", description = "商户登录无效或已过期",
                content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "403", description = "预览不属于当前操作人",
                content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "404", description = "券不存在或不属于当前门店",
                content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "409", description = "预览、券状态或幂等键冲突",
                content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "503", description = "权威依赖或分布式事务暂不可用",
                content = @Content(schema = @Schema(implementation = ErrorResult.class)))
    })
    public Result<VoucherRedemptionVO> confirm(
            @RequestHeader("Idempotency-Key")
            @jakarta.validation.constraints.Pattern(regexp = "^[A-Za-z0-9._:-]{8,128}$") String key,
            @Valid @RequestBody VoucherRedemptionConfirmDTO request) {
        return Result.ok(confirmations.confirm(key, request));
    }

    @PostMapping("/{id}/reversal")
    @Operation(summary = "撤销核销", operationId = "reverseMerchantRedemption")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "撤销成功或幂等重放", useReturnTypeSchema = true),
        @ApiResponse(responseCode = "400", description = "参数或幂等键无效",
                content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "401", description = "商户登录无效或已过期",
                content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "403", description = "核销员无权撤销",
                content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "404", description = "核销记录不存在或不属于当前门店",
                content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "409", description = "已结算、退款中或核销事实冲突",
                content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "503", description = "权威依赖或分布式事务暂不可用",
                content = @Content(schema = @Schema(implementation = ErrorResult.class)))
    })
    public Result<VoucherRedemptionVO> reverse(
            @PathVariable String id,
            @RequestHeader("Idempotency-Key")
            @jakarta.validation.constraints.Pattern(regexp = "^[A-Za-z0-9._:-]{8,128}$") String key,
            @Valid @RequestBody VoucherRedemptionReversalDTO request) {
        return Result.ok(reversals.reverse(identifier(id), key, request));
    }

    @PostMapping("/previews/by-code")
    @Operation(summary = "券码核销预览", operationId = "previewMerchantRedemptionByCode")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "预览成功", useReturnTypeSchema = true),
        @ApiResponse(responseCode = "400", description = "券码格式错误",
                content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "401", description = "商户登录无效或已过期",
                content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "403", description = "商户尚未激活",
                content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "404", description = "券不存在或不属于当前门店",
                content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "409", description = "券状态或有效期不允许核销",
                content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "503", description = "商户、商品或预览存储暂不可用",
                content = @Content(schema = @Schema(implementation = ErrorResult.class)))
    })
    public Result<VoucherRedemptionPreviewVO> preview(
            @Valid @RequestBody VoucherRedemptionPreviewDTO request) {
        return Result.ok(service.preview(request));
    }

    @PostMapping("/previews/by-qr-token")
    @Operation(summary = "固定二维码核销预览", operationId = "previewMerchantRedemptionByQrToken")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "预览成功", useReturnTypeSchema = true),
        @ApiResponse(responseCode = "400", description = "二维码格式错误",
                content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "401", description = "商户登录无效或已过期",
                content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "403", description = "商户尚未激活",
                content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "404", description = "券不存在或不属于当前门店",
                content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "409", description = "二维码、券状态或有效期不允许核销",
                content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "503", description = "商户、商品或预览存储暂不可用",
                content = @Content(schema = @Schema(implementation = ErrorResult.class)))
    })
    public Result<VoucherRedemptionPreviewVO> previewQr(
            @Valid @RequestBody VoucherQrTokenPreviewDTO request) {
        return Result.ok(service.previewByQrToken(request));
    }

    private long identifier(String value) {
        try {
            long parsed = Long.parseLong(value);
            if (parsed < 1) throw new NumberFormatException();
            return parsed;
        } catch (NumberFormatException exception) {
            throw BusinessException.badRequest("INVALID_REDEMPTION_ID", "redemptionId无效");
        }
    }
}
