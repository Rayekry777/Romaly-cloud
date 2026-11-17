package com.roamly.trade.controller.internal;

import com.roamly.trade.service.TradeRefundReadService;

import com.roamly.api.trade.ConsumerRefundOrderResolution;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.Pattern;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

/** 仅向finance退款只读身份暴露消费者自有券到订单的最小解析。 */
@Validated
@RestController
@SecurityRequirement(name = "ServiceIdentity")
@Tag(name = "内部退款交易查询")
public class InternalConsumerRefundOrderController {
    private final TradeRefundReadService service;

    public InternalConsumerRefundOrderController(TradeRefundReadService service) {
        this.service = service;
    }

    @GetMapping("/internal/v1/refund-read/consumers/{userId}/vouchers/{voucherId}/order")
    @Operation(summary = "解析消费者退款券所属订单", operationId = "resolveConsumerRefundOrder")
    public ConsumerRefundOrderResolution resolve(
            @PathVariable @Pattern(regexp = "[1-9]\\d{0,18}") String userId,
            @PathVariable @Pattern(regexp = "[1-9]\\d{0,18}") String voucherId) {
        return service.resolveConsumerOrder(parse(userId), parse(voucherId));
    }

    private long parse(String value) {
        try {
            long parsed = Long.parseLong(value);
            if (parsed > 0) return parsed;
        } catch (NumberFormatException ignored) { }
        throw com.roamly.trade.exception.BusinessException.badRequest("INVALID_ID", "ID必须是正整数字符串");
    }
}
