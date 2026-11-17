package com.roamly.trade.vo;

import com.fasterxml.jackson.annotation.JsonProperty;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.LocalDateTime;

/** 与单体公开契约一致的团购支付结果。 */
@Schema(name = "VoucherPaymentVO", description = "团购支付结果")
public record VoucherPaymentVO(
        @Schema(description = "服务端选择的支付模式", allowableValues = {"MOCK", "WECHAT", "DISABLED"})
        String paymentMode,
        @Schema(description = "当前支付渠道是否可用") boolean paymentAvailable,
        @Schema(description = "渠道不可用时的用户提示") String unavailableMessage,
        @Schema(description = "微信JSAPI参数；未配置时为空") PaymentParams paymentParams,
        @Schema(type = "string") String transactionId,
        @Schema(type = "string") String orderId,
        String status,
        Long amount,
        LocalDateTime paidTime,
        LocalDateTime paymentExpireTime) {

    /** 微信小程序requestPayment需要的服务端签名参数。 */
    @Schema(name = "VoucherPaymentParams", description = "微信支付参数")
    public record PaymentParams(String timeStamp, String nonceStr,
            @JsonProperty("package") String packageValue, String signType, String paySign) {}
}
