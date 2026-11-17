package com.roamly.trade.controller.internal;

import com.roamly.trade.service.TradeRefundReadService;

import com.roamly.api.trade.MerchantRefundCandidateSnapshot;
import com.roamly.api.trade.RefundOrderReference;
import com.roamly.api.trade.RefundVoucherCodeResolution;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.Pattern;
import java.util.List;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 仅向finance暴露退款展示和候选判断所需的trade事实。 */
@Validated
@RestController
@RequestMapping("/internal/v1/refunds")
@SecurityRequirement(name = "ServiceIdentity")
@Tag(name = "内部退款交易查询")
public class InternalTradeRefundReadController {
    private final TradeRefundReadService service;

    public InternalTradeRefundReadController(TradeRefundReadService service) {
        this.service = service;
    }

    @GetMapping("/merchant-candidates/shops/{shopId}/keys/{orderId}/{codeHash}")
    @Operation(summary = "查询商户退款候选交易事实", operationId = "readMerchantRefundCandidate")
    public MerchantRefundCandidateSnapshot candidate(
            @PathVariable @Pattern(regexp = "[1-9]\\d{0,18}") String shopId,
            @PathVariable @Pattern(regexp = "\\d{1,19}") String orderId,
            @PathVariable @Pattern(regexp = "[a-f0-9]{64}") String codeHash) {
        return service.candidate(parsePositive(shopId), parseNonNegative(orderId), codeHash);
    }

    @GetMapping("/order-references/{orderIds}")
    @Operation(summary = "批量查询退款订单展示引用", operationId = "readRefundOrderReferences")
    public List<RefundOrderReference> orderReferences(@PathVariable String orderIds) {
        return service.orderReferences(orderIds);
    }

    @GetMapping("/voucher-code-resolutions/shops/{shopId}/hashes/{codeHash}")
    @Operation(summary = "解析本店退款券码", operationId = "resolveRefundVoucherCode")
    public RefundVoucherCodeResolution resolveVoucher(
            @PathVariable @Pattern(regexp = "[1-9]\\d{0,18}") String shopId,
            @PathVariable @Pattern(regexp = "[a-f0-9]{64}") String codeHash) {
        return service.resolveVoucher(parsePositive(shopId), codeHash);
    }

    private long parsePositive(String value) {
        try {
            long parsed = Long.parseLong(value);
            if (parsed < 1) throw new NumberFormatException();
            return parsed;
        } catch (NumberFormatException exception) {
            throw com.roamly.trade.exception.BusinessException.badRequest("INVALID_ID", "ID必须是正整数字符串");
        }
    }

    private long parseNonNegative(String value) {
        try {
            long parsed = Long.parseLong(value);
            if (parsed < 0) throw new NumberFormatException();
            return parsed;
        } catch (NumberFormatException exception) {
            throw com.roamly.trade.exception.BusinessException.badRequest("INVALID_ID", "orderId必须是非负整数字符串");
        }
    }
}
